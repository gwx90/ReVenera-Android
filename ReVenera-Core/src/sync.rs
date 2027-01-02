//! Conditional writes for portable libraries. An ETag detects edits on the
//! server. A separate in-memory inventory detects records lost on this device
//! between a confirmed merge and the actual export.
use crate::backup::Archive;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeSet, HashMap, HashSet};

#[derive(Debug, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct SyncWriteCondition {
    pub header: String,
    pub value: String,
}

pub(crate) fn strong_tag(tag: &str) -> bool {
    (2..=512).contains(&tag.len())
        && tag.starts_with('"')
        && tag.ends_with('"')
        && tag.as_bytes()[1..tag.len() - 1]
            .iter()
            .all(|b| *b == 33 || (35..=126).contains(b))
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn sync_write_condition(etag: String) -> Option<SyncWriteCondition> {
    if etag.is_empty() {
        Some(SyncWriteCondition {
            header: "If-None-Match".into(),
            value: "*".into(),
        })
    } else if strong_tag(&etag) {
        Some(SyncWriteCondition {
            header: "If-Match".into(),
            value: etag,
        })
    } else {
        None
    }
}

fn text<'a>(v: &'a Value, key: &str) -> &'a str {
    v[key].as_str().unwrap_or_default()
}

fn rows<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    v[key].as_array().map(Vec::as_slice).unwrap_or_default()
}

/// Each identity is length-prefixed. Values such as a book's current page
/// may advance after import, whereas a saved picture identifies a fixed page.
fn fingerprint(fields: &[&str]) -> [u8; 32] {
    let mut hash = Sha256::new();
    for field in fields {
        hash.update((field.len() as u64).to_le_bytes());
        hash.update(field);
    }
    hash.finalize().into()
}

// Both inputs have already passed the v1 parser. Keep no filenames, image
// bytes, account information or free-text titles in the review receipt.
fn collect(
    data: &Archive,
    copies: &HashMap<String, String>,
    mut excluded: Vec<String>,
    exporting: bool,
) -> Option<BTreeSet<[u8; 32]>> {
    if data.skipped != 0 {
        return None;
    }
    let host = &data.host;
    let mut items = BTreeSet::new();
    let mut add = |fields: &[&str]| {
        items.insert(fingerprint(fields));
    };
    excluded.sort_unstable();
    excluded.dedup();
    add(&["scope", &serde_json::to_string(&excluded).ok()?]);
    if data.order.is_some() {
        add(&["order"]);
    }
    if data.insert.is_some() {
        add(&["insert"]);
    }
    for field in ["start", "theme", "mode"] {
        if !text(&host["preferences"], field).is_empty() {
            add(&["preferences", field]);
        }
    }
    for kind in ["local", "pictures"] {
        for row in rows(host, kind) {
            let original = row["id"].as_str()?;
            let id = copies.get(original).map_or(original, String::as_str);
            add(&[kind, id]);
            let digest = text(row, "digest");
            if !digest.is_empty() {
                add(&[kind, id, "digest", digest]);
            }
            if !text(row, "mode").is_empty() {
                add(&[kind, id, "mode"]);
            }
            if kind == "pictures" {
                let key = text(row, "pageKey");
                if !key.is_empty() {
                    add(&[kind, id, "key", key]);
                }
                // A legacy page-number bookmark can acquire a key on import.
                if exporting || key.is_empty() {
                    add(&[kind, id, "page", &row["page"].as_u64()?.to_string()]);
                }
            }
        }
    }
    // A single current position may advance to another chapter. A host
    // that stores just one entry cannot replace a multi-chapter history.
    let mut counts = HashMap::<&str, usize>::new();
    for row in rows(host, "online") {
        *counts.entry(row["book"].as_str()?).or_default() += 1;
    }
    for row in rows(host, "online") {
        let book = row["book"].as_str()?;
        add(&["online", book]);
        if exporting || counts[book] > 1 {
            add(&["online", book, row["chapter"].as_str()?]);
        }
    }
    for name in &data.folders {
        add(&["folders", name]);
    }
    for row in &data.favorites {
        let b = &row.book;
        let id = if b.key == "@local" {
            copies.get(&b.id).unwrap_or(&b.id)
        } else {
            &b.id
        };
        add(&["favorites", &row.folder, &b.key, id]);
    }
    for row in &data.downloads {
        add(&[
            "downloads",
            &row.book.key,
            &row.book.id,
            &row.chapter.group,
            &row.chapter.id,
        ]);
    }
    for row in &data.pictures {
        add(&[
            "pictures",
            &row.book.key,
            &row.book.id,
            &row.chapter.group,
            &row.chapter.id,
            &row.page.to_string(),
            &row.image,
        ]);
    }
    Some(items)
}

// A packed sequence of fixed-length digests avoids sending thousands of
// strings through the binding. The scope is always present, even if empty.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn sync_inventory(
    content: String,
    copies: HashMap<String, String>,
    excluded: Vec<String>,
) -> Option<Vec<u8>> {
    let data = Archive::parse(&content, &HashSet::new()).ok()?;
    inventory(&data, &copies, excluded)
}

pub(crate) fn inventory(
    data: &Archive,
    copies: &HashMap<String, String>,
    excluded: Vec<String>,
) -> Option<Vec<u8>> {
    Some(
        collect(data, copies, excluded, false)?
            .into_iter()
            .flatten()
            .collect(),
    )
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn sync_covers(inventory: Vec<u8>, content: String, excluded: Vec<String>) -> bool {
    Archive::parse(&content, &HashSet::new()).is_ok_and(|data| covers(&inventory, &data, excluded))
}

pub(crate) fn covers(inventory: &[u8], data: &Archive, excluded: Vec<String>) -> bool {
    if inventory.is_empty() || !inventory.len().is_multiple_of(32) {
        return false;
    }
    let Some(present) = collect(data, &HashMap::new(), excluded, true) else {
        return false;
    };
    inventory
        .chunks_exact(32)
        .all(|item| present.contains(item))
}
