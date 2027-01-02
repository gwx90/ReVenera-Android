//! Downloads are persisted by the platform. These decisions operate only on
//! the ordered queue and committed checkpoints, never on UI task handles.
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use sha2::{Digest, Sha256};
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct DownloadRow {
    pub id: String,
    pub status: String,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct DownloadOrder {
    pub ordered: Vec<String>,
    pub queued_jobs: Vec<String>,
}

fn status(s: &str) -> Option<&'static str> {
    Some(match s {
        "QUEUED" | "queued" => "queued",
        "RUNNING" | "running" => "running",
        "PAUSED" | "paused" => "paused",
        "ERROR" | "failed" => "failed",
        "complete" => "complete",
        _ => return None,
    })
}

/// A promotion changes rank only. The active transfer stays active, paused
/// and failed transfers still require an explicit resume, and completed rows
/// remain available to the offline reader.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_order(
    mut rows: Vec<DownloadRow>,
    promote: Option<String>,
) -> Option<DownloadOrder> {
    if let Some(id) = promote {
        let pos = rows.iter().position(|r| r.id == id)?;
        if status(&rows[pos].status)? == "complete" {
            return None;
        }
        rows[..=pos].rotate_right(1);
    }
    let mut seen = HashSet::new();
    let mut queued_jobs = vec![];
    for row in &rows {
        if row.id.is_empty() || !seen.insert(&row.id) {
            return None;
        }
        if status(&row.status)? == "queued" {
            queued_jobs.push(row.id.clone());
        }
    }
    Some(DownloadOrder {
        ordered: rows.into_iter().map(|r| r.id).collect(),
        queued_jobs,
    })
}

/// Room stores Android's original upper-case labels. SourceShelf stores
/// lower-case labels and claims a running job in memory for each page.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_transition(current: String, action: String) -> Option<String> {
    let next = match (status(&current)?, action.as_str()) {
        ("queued", "start") => "running",
        ("queued" | "running", "pause") => "paused",
        ("paused" | "failed", "resume") | ("running", "recover" | "checkpoint") => "queued",
        ("running", "fail") | ("queued", "scheduleFailed") | (_, "missingPage") => "failed",
        ("running", "publish") => "complete",
        (_, "cancelDownload") => "removed",
        _ => return None,
    };
    Some(if current.as_bytes()[0].is_ascii_uppercase() {
        if next == "failed" {
            "ERROR".into()
        } else {
            next.to_ascii_uppercase()
        }
    } else {
        next.into()
    })
}

/// Counters can be pages or bytes. Never publish an empty or overfull result.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_complete(done: i64, total: i64) -> bool {
    total > 0 && done == total
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct DownloadCheckpoint {
    pub signature: String,
    pub reuse: bool,
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_checkpoint(
    pages: Vec<String>,
    saved: Option<String>,
) -> Option<DownloadCheckpoint> {
    if pages.is_empty() {
        return None;
    }
    // Retain SourceShelf v1's signature without constructing one long string
    // of digests or persisting the source's signed URLs.
    let mut hash = Sha256::new();
    for page in pages {
        if page.trim().is_empty() {
            return None;
        }
        hash.update(URL_SAFE_NO_PAD.encode(Sha256::digest(page.as_bytes())));
    }
    let signature = URL_SAFE_NO_PAD.encode(hash.finalize());
    Some(DownloadCheckpoint {
        reuse: saved.as_ref() == Some(&signature),
        signature,
    })
}

const MIB: i64 = 1024 * 1024;

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_block_size(size: i64) -> i64 {
    if size > 1024 * MIB {
        64 * MIB
    } else if size > 512 * MIB {
        32 * MIB
    } else {
        16 * MIB
    }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct ArchiveCheckpoint {
    pub signature: String,
    pub block: i64,
    pub offsets: Vec<i64>,
}

/// The offsets file starts with the identity of the original URL, final URL,
/// size and strong entity tag. A weak or missing validator requires a new
/// sequential stream. A different resource must never inherit a byte range.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_archive_plan(
    size: i64,
    url: String,
    target: String,
    etag: String,
    saved: Vec<String>,
) -> Option<ArchiveCheckpoint> {
    let tag = etag.strip_prefix('"')?.strip_suffix('"')?;
    if !(1..=8192 * MIB).contains(&size)
        || !tag.bytes().all(|b| b == b'!' || (b'#'..=b'~').contains(&b))
        || [&url, &target]
            .iter()
            .any(|s| s.is_empty() || s.contains(['\r', '\n']))
    {
        return None;
    }
    let signature = format!(
        "{:x}",
        Sha256::digest(format!("{url}\n{target}\n{size}\n{etag}"))
    );
    let block = download_block_size(size);
    let count = ((size - 1) / block + 1) as usize;
    let mut offsets = vec![0; count];
    if saved.len() == count + 1 && saved[0] == signature {
        for (i, value) in offsets.iter_mut().enumerate() {
            let length = block.min(size - i as i64 * block);
            if let Ok(offset) = saved[i + 1].parse::<i64>() {
                if (0..=length).contains(&offset) {
                    *value = offset;
                }
            }
        }
    }
    Some(ArchiveCheckpoint {
        signature,
        block,
        offsets,
    })
}

/// Recovery accepts only relative names of completed checkpoints. The host
/// must first reject symlinks and verify type and containment.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn download_keep_file(name: String, archive_complete: bool) -> bool {
    let index = |s: &str| {
        !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit()) && s.parse::<i32>().is_ok()
    };
    match name.as_str() {
        "cover" | "images.json" => true,
        "archive.part" | "archive.offsets" => !archive_complete,
        "archive.zip" | "archive.complete" => archive_complete,
        _ => name
            .strip_prefix("pages-")
            .and_then(|s| s.split_once('/'))
            .is_some_and(|(chapter, page)| {
                index(chapter) && (page.is_empty() || page == "plan" || index(page))
            }),
    }
}
