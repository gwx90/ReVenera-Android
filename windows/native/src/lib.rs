//! Layout, reading, local archive and source operations for the WinUI host.
mod comic;
mod rules;
mod sources;
use revenera_core::{resolve_layout, LayoutConfig, LayoutEntry, LayoutError, ResolvedLayout};
use serde::Deserialize;
use std::panic::catch_unwind;

const LIMIT: usize = 64 * 1024;
const INVALID: i32 = -1;
const INVALID_ID: i32 = -2;
const DUPLICATE: i32 = -3;
const INTERNAL: i32 = -4;
const FUTURE: i32 = -5;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    entries: Vec<Entry>,
    saved: Option<Saved>,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Entry {
    id: String,
    hidden: bool,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Saved {
    schema_version: i32,
    ordered_ids: Vec<String>,
    hidden_ids: Vec<String>,
}

impl From<Saved> for LayoutConfig {
    fn from(saved: Saved) -> Self {
        Self {
            schema_version: saved.schema_version,
            ordered_ids: saved.ordered_ids,
            hidden_ids: saved.hidden_ids,
            is_customized: true,
        }
    }
}

fn layout(entries: Vec<Entry>, saved: Option<Saved>) -> Result<ResolvedLayout, i32> {
    let entries = entries
        .into_iter()
        .map(|entry| LayoutEntry {
            id: entry.id,
            hidden_by_default: entry.hidden,
        })
        .collect();
    let result = resolve_layout(entries, saved.map(Into::into)).map_err(|e| match e {
        LayoutError::InvalidId { .. } => INVALID_ID,
        LayoutError::DuplicateId { .. } => DUPLICATE,
    })?;
    if !result.can_save {
        return Err(FUTURE);
    }
    Ok(result)
}

fn resolve(bytes: &[u8]) -> Result<Vec<u8>, i32> {
    let request: Request = serde_json::from_slice(bytes).map_err(|_| INVALID)?;
    let result = layout(request.entries, request.saved)?;
    serde_json::to_vec(&result.visible_ids).map_err(|_| INTERNAL)
}

/// Returns the required UTF-8 byte count on success. No partial write on a short
/// buffer. Negative results are errors. Neither pointer is retained or freed.
///
/// # Safety
/// The caller must provide valid, non-overlapping regions for the duration of
/// the call: readable input and writable output. A zero capacity allows null.
#[no_mangle]
pub unsafe extern "C" fn rv_layout_v1(
    input: *const u8,
    length: usize,
    output: *mut u8,
    capacity: usize,
) -> i32 {
    unsafe { respond(input, length, output, capacity, LIMIT, resolve) }
}

// Both pure entry points share rv_layout_v1's caller-owned buffer contract.
unsafe fn respond(
    input: *const u8,
    length: usize,
    output: *mut u8,
    capacity: usize,
    limit: usize,
    run: fn(&[u8]) -> Result<Vec<u8>, i32>,
) -> i32 {
    if input.is_null() || !(1..=limit).contains(&length) || (capacity > 0 && output.is_null()) {
        return INVALID;
    }
    catch_unwind(|| {
        // SAFETY: validated length and the call's readable-buffer contract.
        match run(unsafe { std::slice::from_raw_parts(input, length) }) {
            Ok(bytes) => {
                if capacity >= bytes.len() {
                    // SAFETY: caller supplies non-overlapping storage of at least capacity.
                    unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), output, bytes.len()) };
                }
                bytes.len() as i32
            }
            Err(code) => code,
        }
    })
    .unwrap_or(INTERNAL)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn no_partial_write() {
        let input = br#"{"entries":[{"id":"local.book","hidden":false}]}"#;
        let mut buffer = [7u8; 32];
        unsafe {
            let needed = rv_layout_v1(input.as_ptr(), input.len(), std::ptr::null_mut(), 0);
            assert_eq!(needed, 14);
            assert_eq!(
                rv_layout_v1(input.as_ptr(), input.len(), buffer.as_mut_ptr(), 13),
                needed
            );
            assert_eq!(buffer, [7; 32]);
            assert_eq!(
                rv_layout_v1(input.as_ptr(), input.len(), buffer.as_mut_ptr(), 14),
                needed
            );
            assert_eq!(&buffer[..14], br#"["local.book"]"#);
            assert_eq!(buffer[14], 7);
        }
    }
    #[test]
    fn malformed_or_unreadable() {
        let data = b"x";
        unsafe {
            for (p, n) in [
                (std::ptr::null(), 1),
                (data.as_ptr(), 0),
                (data.as_ptr(), LIMIT + 1),
                (data.as_ptr(), 1),
            ] {
                assert_eq!(rv_layout_v1(p, n, std::ptr::null_mut(), 0), INVALID);
            }
            assert_eq!(
                rv_layout_v1(data.as_ptr(), 1, std::ptr::null_mut(), 3),
                INVALID
            );
        }
    }
}
