//! Keep archive data on one side of the ABI until the caller copies it.
use super::{INTERNAL, INVALID};
use revenera_core::ComicError;
use serde::Deserialize;
use std::panic::catch_unwind;

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "camelCase", deny_unknown_fields)]
enum Request {
    Index {
        path: String,
        verify: bool,
        key: String,
        fallback: u32,
    },
    Page {
        path: String,
        key: String,
    },
    Folder {
        path: String,
        destination: String,
    },
}

fn report(error: ComicError) -> i32 {
    match error {
        ComicError::Unavailable => -2,
        ComicError::InvalidArchive => -3,
        ComicError::InvalidImage => -5,
        ComicError::Limit => -6,
        ComicError::MissingPage => -7,
    }
}

fn read(input: &[u8]) -> Result<Vec<u8>, i32> {
    match serde_json::from_slice(input).map_err(|_| INVALID)? {
        Request::Index {
            path,
            verify,
            key,
            fallback,
        } => revenera_core::comic_index(path, verify, key, fallback)
            .map(String::into_bytes)
            .map_err(report),
        Request::Page { path, key } => revenera_core::comic_page(path, key).map_err(report),
        Request::Folder { path, destination } => {
            revenera_core::comic_from_folder(path, destination)
                .map(|()| b"true".to_vec())
                .map_err(report)
        }
    }
}

/// On success the returned length and output pointer belong together. Free
/// exactly once with rv_free_comic_v1 after copying the bytes. No second
/// decompression or verification pass is required to query the result size.
///
/// # Safety
/// input must be readable for length bytes and output must point to writable
/// pointer storage that does not overlap the request.
#[no_mangle]
pub unsafe extern "C" fn rv_comic_v1(input: *const u8, length: usize, output: *mut *mut u8) -> i32 {
    if input.is_null() || output.is_null() || !(1..=512 * 1024).contains(&length) {
        return INVALID;
    }
    catch_unwind(|| {
        // SAFETY: caller guarantees the extent of this non-null request.
        match read(unsafe { std::slice::from_raw_parts(input, length) }) {
            Ok(bytes) if (1..=256 * 1024 * 1024).contains(&bytes.len()) => {
                let count = bytes.len() as i32;
                // SAFETY: output has pointer-sized writable storage.
                unsafe { output.write(Box::into_raw(bytes.into_boxed_slice()) as *mut u8) };
                count
            }
            Ok(_) => INVALID,
            Err(code) => code,
        }
    })
    .unwrap_or(INTERNAL)
}

/// # Safety
/// bytes and length must be an active pair from rv_comic_v1 or rv_sources_perform_v1.
#[no_mangle]
pub unsafe extern "C" fn rv_free_comic_v1(bytes: *mut u8, length: i32) {
    if !bytes.is_null() && length > 0 {
        let slice = std::ptr::slice_from_raw_parts_mut(bytes, length as usize);
        // SAFETY: this is the original allocation and size returned to the caller.
        drop(unsafe { Box::from_raw(slice) });
    }
}

#[test]
fn errors_do_not_transfer_ownership() {
    let mut out = std::ptr::null_mut();
    let invalid = b"{}";
    unsafe {
        assert_eq!(rv_comic_v1(invalid.as_ptr(), 2, &mut out), INVALID);
        assert_eq!(
            rv_comic_v1(invalid.as_ptr(), 2, std::ptr::null_mut()),
            INVALID
        );
        assert_eq!(rv_comic_v1(std::ptr::null(), 2, &mut out), INVALID);
    }
    assert!(out.is_null());
}
