//! Hosts own the storage transactions and the payload associated with each
//! position. A history row on screen and a saved chapter are different views
//! of the same ordered events, including on devices without a clock per row.
use serde::{Deserialize, Serialize};
use std::cmp::Reverse;
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ReaderEntry {
    /// Scoped identity (source + work, or a namespaced local copy).
    pub book: String,
    /// Includes the volume. A standalone file uses a single empty chapter.
    pub chapter: String,
    /// Use zero for an already ordered stream, e.g. a v1 import.
    #[serde(default)]
    pub order: i64,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReaderHistory {
    /// Indices into the input, newest first, one per chapter.
    pub positions: Vec<i32>,
    /// Indices into the same input, one per book for history and home.
    pub recent: Vec<i32>,
}

/// New entries precede the existing snapshot. A private visit cannot move
/// an older book to the front or change its stored page. Explicit deletion
/// applies to all chapters, including entries without a resolved title.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_history(
    rows: Vec<ReaderEntry>,
    incoming: i32,
    private_mode: bool,
    deleted: Vec<String>,
) -> ReaderHistory {
    let incoming = incoming.max(0) as usize;
    let start = if private_mode { incoming } else { 0 };
    let deleted: HashSet<_> = deleted.into_iter().collect();
    let mut indices: Vec<_> = (start..rows.len())
        .filter(|&i| !deleted.contains(&rows[i].book))
        .collect();
    // A confirmed import or a new reader event supersedes the snapshot,
    // even if the clock moved back. Timestamps order each stream separately.
    indices.sort_by_key(|&i| (i >= incoming, Reverse(rows[i].order)));
    let mut books = HashSet::new();
    let mut chapters = HashSet::new();
    let mut positions = Vec::new();
    let mut recent = Vec::new();
    for i in indices {
        let entry = &rows[i];
        if chapters.insert((&entry.book, &entry.chapter)) {
            positions.push(i as i32);
            if books.insert(&entry.book) {
                recent.push(i as i32);
            }
        }
    }
    ReaderHistory { positions, recent }
}

/// Preserve both legacy ordinal markers and stable IDs until a complete
/// directory can promote the former. A newer page never resets older reads.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_merge_read(existing: Vec<String>, incoming: Vec<String>) -> Vec<String> {
    let mut seen = HashSet::new();
    existing
        .into_iter()
        .chain(incoming)
        .filter(|s| !s.is_empty() && seen.insert(s.clone()))
        .collect()
}

/// Browsing can return URLs and signed requests as opaque IDs. Keep those
/// positions digest-only. A display label is optional for an otherwise
/// routable book. This local index is separate from the portable history.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_title(source: String, id: String, title: String) -> Option<String> {
    fn plain(value: &str) -> bool {
        if value.trim().is_empty() || value.len() > 8192 || value.chars().any(char::is_control) {
            return false;
        }
        let lower = value.to_ascii_lowercase();
        ![
            "//",
            "://",
            "data:",
            "file:",
            "javascript:",
            "token=",
            "password=",
            "authorization:",
            "bearer ",
            "cookie:",
            "signature=",
            "api_key=",
        ]
        .iter()
        .any(|s| lower.contains(s))
    }
    if !crate::source_host::valid_source_key(&source)
        || source == "local"
        || !plain(&id)
        || id.contains(['?', '#', '\\', ':', '='])
    {
        return None;
    }
    Some(if plain(&title) { title } else { String::new() })
}
