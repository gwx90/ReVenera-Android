//! The .NET SafeHandle owns one Arc. P/Invoke keeps it alive during both
//! perform and cancel, so a cancelled page can release its handle immediately.
use super::{INTERNAL, INVALID};
use revenera_core::SourceShelf;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;
use std::sync::Arc;

// Includes JSON escaping for a 16 MiB backup or favorites file. The core
// enforces the smaller per-operation limits after parsing this envelope.
pub(super) const REQUEST_LIMIT: usize = 40 * 1024 * 1024;

unsafe fn text(bytes: *const u8, length: usize) -> Option<String> {
    if bytes.is_null() || !(1..=REQUEST_LIMIT).contains(&length) {
        return None;
    }
    // SAFETY: the caller pins the full array, not just its first byte.
    std::str::from_utf8(unsafe { std::slice::from_raw_parts(bytes, length) })
        .ok()
        .map(str::to_owned)
}

/// # Safety
/// The directory must be readable UTF-8. A non-null key points to 32 bytes.
#[no_mangle]
pub unsafe extern "C" fn rv_sources_open_v1(
    directory: *const u8,
    length: usize,
    external: i32,
    key: *const u8,
) -> *const SourceShelf {
    catch_unwind(|| {
        let directory = unsafe { text(directory, length) }?;
        let vault_key = if key.is_null() {
            Vec::new()
        } else {
            unsafe { std::slice::from_raw_parts(key, 32) }.to_vec()
        };
        SourceShelf::new(directory, external == 1, vault_key)
            .ok()
            .map(Arc::into_raw)
    })
    .ok()
    .flatten()
    .unwrap_or(ptr::null())
}

/// # Safety
/// Close exactly once, after the last perform/cancel call has returned.
#[no_mangle]
pub unsafe extern "C" fn rv_sources_close_v1(handle: *const SourceShelf) {
    if !handle.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| drop(unsafe { Arc::from_raw(handle) })));
    }
}

/// # Safety
/// The handle must be open, and input readable for length bytes. The returned
/// nonzero output is released once with rv_free_comic_v1(output, result).
#[no_mangle]
pub unsafe extern "C" fn rv_sources_perform_v1(
    handle: *const SourceShelf,
    input: *const u8,
    length: usize,
    output: *mut *mut u8,
) -> i32 {
    if handle.is_null() || output.is_null() {
        return INVALID;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let Some(request) = (unsafe { text(input, length) }) else {
            return INVALID;
        };
        let data = unsafe { &*handle }.perform(request).into_bytes();
        let Ok(count) = i32::try_from(data.len()) else {
            return INTERNAL;
        };
        if count <= 0 {
            return INTERNAL;
        }
        // SAFETY: the caller supplies writable pointer-sized storage.
        unsafe { output.write(Box::into_raw(data.into_boxed_slice()).cast()) };
        count
    }))
    .unwrap_or(INTERNAL)
}

/// # Safety
/// Handle must be open. Key must point to length readable bytes unless empty.
#[no_mangle]
pub unsafe extern "C" fn rv_sources_cancel_v1(
    handle: *const SourceShelf,
    key: *const u8,
    length: usize,
) {
    if !handle.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            let key = if length == 0 {
                String::new()
            } else if let Some(key) = unsafe { text(key, length) } {
                key
            } else {
                return;
            };
            unsafe { &*handle }.cancel(key);
        }));
    }
}

#[test]
fn reject_invalid_handles_or_text_without_transferring_ownership() {
    let mut out = ptr::null_mut();
    unsafe {
        assert_eq!(
            rv_sources_perform_v1(ptr::null(), ptr::null(), 0, &mut out),
            INVALID
        );
        assert!(rv_sources_open_v1([0xffu8].as_ptr(), 1, 0, ptr::null()).is_null());
        rv_sources_cancel_v1(ptr::null(), ptr::null(), 0);
        rv_sources_close_v1(ptr::null());
    }
    assert!(out.is_null());
}
