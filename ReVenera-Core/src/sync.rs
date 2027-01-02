//! Conditional writes for portable libraries. An ETag detects edits on the
//! server. A separate in-memory inventory detects records lost on this device
//! between a confirmed merge and the actual export.
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};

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
    content: &str,
    copies: &HashMap<String, String>,
    mut excluded: Vec<String>,
    exporting: bool,
) -> Option<HashSet<[u8; 32]>> {
    if content.len() > 16 << 20 {
        return None;
    }
    let data: Value = serde_json::from_str(content).ok()?;
    if data["format"] != "revenera.portable" || data["version"] != 1 || !data["host"].is_object() {
        return None;
    }
    let host = &data["host"];
    let mut items = HashSet::new();
    let mut add = |fields: &[&str]| {
        items.insert(fingerprint(fields));
    };
    excluded.sort_unstable();
    excluded.dedup();
    add(&["scope", &serde_json::to_string(&excluded).ok()?]);
    for field in ["order", "insert"] {
        if !text(&data, field).is_empty() {
            add(&[field]);
        }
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
    for row in rows(host, "online") {
        add(&["online", row["book"].as_str()?]);
    }
    for name in rows(&data, "folders") {
        add(&["folders", name.as_str()?]);
    }
    for kind in ["favorites", "downloads", "pictures"] {
        for row in rows(&data, kind) {
            let b = &row["book"];
            let source = b["key"].as_str()?;
            let id = b["id"].as_str()?;
            if kind == "favorites" {
                let identity = if source == "@local" {
                    copies.get(id).map_or(id, String::as_str)
                } else {
                    id
                };
                add(&[kind, row["folder"].as_str()?, source, identity]);
            } else {
                let chapter = &row["chapter"];
                let group = text(chapter, "group");
                let ep = chapter["id"].as_str()?;
                if kind == "downloads" {
                    add(&[kind, source, id, group, ep]);
                } else {
                    let page = row["page"].as_u64()?.to_string();
                    add(&[kind, source, id, group, ep, &page, row["image"].as_str()?]);
                }
            }
        }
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
    inventory(&content, &copies, excluded)
}

pub(crate) fn inventory(
    content: &str,
    copies: &HashMap<String, String>,
    excluded: Vec<String>,
) -> Option<Vec<u8>> {
    Some(
        collect(content, copies, excluded, false)?
            .into_iter()
            .flatten()
            .collect(),
    )
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn sync_covers(inventory: Vec<u8>, content: String, excluded: Vec<String>) -> bool {
    covers(&inventory, &content, excluded)
}

pub(crate) fn covers(inventory: &[u8], content: &str, excluded: Vec<String>) -> bool {
    if inventory.is_empty() || !inventory.len().is_multiple_of(32) {
        return false;
    }
    let Some(present) = collect(content, &HashMap::new(), excluded, true) else {
        return false;
    };
    inventory
        .chunks_exact(32)
        .all(|item| present.contains(item))
}
