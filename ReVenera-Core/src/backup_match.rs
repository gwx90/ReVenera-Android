//! Portable IDs are opaque file names, never paths or display titles. Only the
//! host can enumerate and fingerprint its own authorized copies.
use serde::{Deserialize, Serialize};
use std::{collections::HashMap, hash::Hash};

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Deserialize)]
pub struct BackupCopy {
    pub id: String,
    pub digest: String,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Serialize)]
pub struct BackupCopyPlan {
    /// Candidate indices the host must hash before calling again. No provisional
    /// matches are exposed. This also pins name-only matches for the commit.
    pub fingerprint: Vec<i32>,
    /// One candidate index per input row, or -1 for missing or ambiguous.
    pub targets: Vec<i32>,
}

fn index<K: Eq + Hash>(keys: impl Iterator<Item = K>) -> HashMap<K, Option<i32>> {
    let mut by_key = HashMap::new();
    for (i, key) in keys.enumerate() {
        by_key
            .entry(key)
            .and_modify(|n| *n = None)
            .or_insert(Some(i as i32));
    }
    by_key
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn backup_copy_plan(entries: Vec<BackupCopy>, copies: Vec<BackupCopy>) -> BackupCopyPlan {
    // A picture, position and favorite may reference the same original. Use
    // the strongest evidence across all rows, regardless of their order.
    let mut wanted = HashMap::new();
    for row in &entries {
        let claim = wanted.entry(row.id.as_str()).or_insert(Some(""));
        if !row.digest.is_empty() && claim.is_some() {
            *claim = claim
                .filter(|h| h.is_empty() || *h == row.digest)
                .map(|_| row.digest.as_str());
        }
    }

    // First check named copies. A rename requires scanning *all* remaining
    // candidates, since returning the first digest match can pick the wrong book.
    let pending = |all: bool| BackupCopyPlan {
        fingerprint: copies
            .iter()
            .enumerate()
            .filter(|(_, c)| c.digest.is_empty() && (all || wanted.contains_key(c.id.as_str())))
            .map(|(i, _)| i as i32)
            .collect(),
        targets: vec![],
    };
    let named = pending(false);
    if !named.fingerprint.is_empty() {
        return named;
    }
    let names = index(copies.iter().map(|c| c.id.as_str()));
    let exact = index(copies.iter().map(|c| (c.id.as_str(), c.digest.as_str())));
    let mut hashes = None;
    let mut matched = HashMap::new();
    let mut owners = HashMap::new();
    for (&id, &claim) in &wanted {
        let Some(hash) = claim else { continue };
        let target = if hash.is_empty() {
            names.get(id).copied().flatten()
        } else if let Some(&named) = exact.get(&(id, hash)) {
            named
        } else {
            if hashes.is_none() {
                let remaining = pending(true);
                if !remaining.fingerprint.is_empty() {
                    return remaining;
                }
            }
            hashes
                .get_or_insert_with(|| index(copies.iter().map(|c| c.digest.as_str())))
                .get(hash)
                .copied()
                .flatten()
        };
        if let Some(target) = target {
            matched.insert(id, target);
            // Two independently named books may not overwrite each other's
            // progress. An exact source name takes precedence over an alias.
            let name = copies[target as usize].id.as_str();
            owners
                .entry(target)
                .and_modify(|owner| {
                    if id == name {
                        *owner = Some(id);
                    } else if *owner != Some(name) {
                        *owner = None;
                    }
                })
                .or_insert(Some(id));
        }
    }
    let targets = entries
        .iter()
        .map(|row| {
            matched
                .get(row.id.as_str())
                .copied()
                .filter(|target| owners[target] == Some(row.id.as_str()))
                .unwrap_or(-1)
        })
        .collect();
    BackupCopyPlan {
        fingerprint: vec![],
        targets,
    }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Deserialize)]
pub struct BackupPageRef {
    pub key: String,
    pub page: i32,
}

/// Unlike opening an edited book manually, restoring cannot silently clamp
/// a missing chapter to a different page. Input ordinals are one-based, output
/// indices zero-based. A PDF supplies a page count and no archive paths.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn backup_pages(keys: Vec<String>, total: i32, entries: Vec<BackupPageRef>) -> Vec<i32> {
    if total <= 0 || (!keys.is_empty() && keys.len() != total as usize) {
        return vec![-1; entries.len()];
    }
    let pages = index(keys.iter().map(String::as_str));
    entries
        .iter()
        .map(|point| {
            if point.page <= 0 {
                -1
            } else if point.key.is_empty() {
                if point.page <= total {
                    point.page - 1
                } else {
                    -1
                }
            } else {
                pages
                    .get(point.key.as_str())
                    .copied()
                    .flatten()
                    .unwrap_or(-1)
            }
        })
        .collect()
}
