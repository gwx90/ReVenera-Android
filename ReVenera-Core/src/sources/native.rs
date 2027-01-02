//! The only unsafe boundary. No JS handle or borrowed pointer leaves the
//! synchronous call, and the VM is created, used and dropped on its worker.
use super::{Result, SourceCancellation, SourceError, SourceTransport, MAX_OUTPUT};
use serde_json::Value;
use std::ffi::{c_char, c_int, c_void};
use std::ptr::{self, NonNull};
use std::sync::Arc;
use std::time::{Duration, Instant};

const BOOT: &str = concat!(
    "globalThis.appVersion = '1.6.5';\n",
    include_str!("../../../core/jsengine/src/main/assets/init.js"),
    "\n",
    include_str!("browse.js"),
    include_str!("dispatch.js"),
    "\0"
);

type Stop = unsafe extern "C" fn(*mut c_void, c_int) -> c_int;
type Exchange =
    unsafe extern "C" fn(*mut c_void, *const c_char, usize, *mut usize) -> *const c_char;

unsafe extern "C" {
    fn rv_source_create(boot: *const c_char, len: usize, stop: Stop, io: Exchange) -> *mut c_void;
    fn rv_source_call(
        vm: *mut c_void,
        call: *mut c_void,
        json: *const c_char,
        length: usize,
        size: *mut usize,
    ) -> *const c_char;
    fn rv_source_release(vm: *mut c_void, value: *const c_char);
    fn rv_source_has_jobs(vm: *mut c_void) -> c_int;
    fn rv_source_free(vm: *mut c_void);
}

struct Call<'a> {
    key: &'a str,
    transport: Option<&'a dyn SourceTransport>,
    cancel: Arc<SourceCancellation>,
    deadline: Instant,
    reply: String,
}

impl Call<'_> {
    fn check(&self) -> Result<()> {
        if self.cancel.is_cancelled() {
            return Err(SourceError::Cancelled);
        }
        if Instant::now() >= self.deadline {
            return Err(SourceError::Timeout);
        }
        Ok(())
    }

    fn dispatch(&self, bytes: &[u8]) -> Option<String> {
        self.check().ok()?;
        let request: Value = serde_json::from_slice(bytes).ok()?;
        if request["method"] == "app_version" {
            return Some(crate::source_host::app_accepts(request["minimum"].as_str()?).to_string());
        }
        // Host-only adapters ask the same bounded, dependency-light functions
        // as the Android VM. None of these paths needs network access.
        match request["method"].as_str()? {
            "capabilities" => {
                let methods = serde_json::from_value(request["methods"].clone()).ok()?;
                let keys = crate::source_capabilities(methods, request["multiFolder"] == true);
                return serde_json::to_string(&keys).ok();
            }
            "settings" => {
                return serde_json::to_string(&crate::source_forms::settings_menu(
                    &request["rows"],
                ))
                .ok();
            }
            "validator" => {
                let valid = crate::source_setting_valid(
                    request["pattern"].as_str()?.into(),
                    request["input"].as_str()?.into(),
                );
                return Some((valid == Some(true)).to_string());
            }
            "exception" => {
                return Some(crate::source_error_code(
                    request["message"].as_str()?.into(),
                ))
            }
            _ => {}
        }
        if request["method"] == "relogin" {
            return Some(
                crate::source_relogin(
                    request["operation"].as_str()?.into(),
                    request["expired"] == true,
                    request["password"] == true,
                    false,
                )
                .to_string(),
            );
        }
        let host = self.transport?;
        let url = request["url"].as_str()?;
        if !url.starts_with("https://") && !url.starts_with("http://") {
            return None;
        }
        match request["method"].as_str()? {
            "http" if request["http_method"].is_string() => (),
            "cookie" if matches!(request["function"].as_str(), Some("get" | "set" | "delete")) => {}
            _ => return None,
        }
        let reply = host.exchange(
            self.key.to_owned(),
            request.to_string(),
            self.cancel.clone(),
        );
        (self.check().is_ok() && !reply.is_empty() && reply.len() <= MAX_OUTPUT).then_some(reply)
    }
}

unsafe extern "C" fn stop(state: *mut c_void, idle: c_int) -> c_int {
    // SAFETY: engine.c only calls back inside rv_source_call on its own worker.
    let call = unsafe { &*state.cast::<Call>() };
    if idle != 0 {
        std::thread::sleep(Duration::from_millis(2));
    }
    call.check().is_err().into()
}

unsafe extern "C" fn exchange(
    state: *mut c_void,
    json: *const c_char,
    len: usize,
    size: *mut usize,
) -> *const c_char {
    if len > MAX_OUTPUT {
        return ptr::null();
    }
    // SAFETY: QuickJS holds the input string during this callback and copies
    // the returned bytes before the next invocation or the end of this call.
    let (call, bytes) = unsafe {
        (
            &mut *state.cast::<Call>(),
            std::slice::from_raw_parts(json.cast::<u8>(), len),
        )
    };
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| call.dispatch(bytes)));
    let Ok(Some(reply)) = result else {
        return ptr::null();
    };
    call.reply = reply;
    unsafe { *size = call.reply.len() };
    call.reply.as_ptr().cast()
}

pub(super) struct Engine<'a> {
    vm: NonNull<c_void>,
    key: &'a str,
    transport: Option<&'a dyn SourceTransport>,
}

/// Run modifyImage on the existing source worker, using the same linked
/// engine but an ephemeral context with no source session or HTTP bridge.
pub(super) fn canvas(message: &str, cancel: Arc<SourceCancellation>) -> Result<String> {
    const CANVAS: &str = concat!(include_str!("canvas.js"), "\0");
    let mut vm = Engine::with_boot("", None, CANVAS).ok_or(SourceError::SourceError)?;
    vm.execute(message, cancel)
}

impl<'a> Engine<'a> {
    pub(super) fn new(key: &'a str, transport: Option<&'a dyn SourceTransport>) -> Option<Self> {
        Self::with_boot(key, transport, BOOT)
    }

    fn with_boot(
        key: &'a str,
        transport: Option<&'a dyn SourceTransport>,
        boot: &'static str,
    ) -> Option<Self> {
        // SAFETY: Only the two trusted built-in programs reach JS_Eval.
        // Each includes the required additional NUL after the supplied length.
        let len = boot.strip_suffix('\0')?.len();
        let raw = unsafe { rv_source_create(boot.as_ptr().cast(), len, stop, exchange) };
        Some(Self {
            vm: NonNull::new(raw)?,
            key,
            transport,
        })
    }

    pub(super) fn has_pending_jobs(&self) -> bool {
        unsafe { rv_source_has_jobs(self.vm.as_ptr()) != 0 }
    }

    pub(super) fn execute(
        &mut self,
        message: &str,
        cancel: Arc<SourceCancellation>,
    ) -> Result<String> {
        let mut call = Call {
            key: self.key,
            transport: self.transport,
            cancel,
            deadline: Instant::now() + Duration::from_secs(15),
            reply: String::new(),
        };
        call.check()?;
        let mut len = 0;
        // SAFETY: the VM is uniquely owned, Call and the input outlive all
        // callbacks. Exactly one release follows every non-null result.
        let value = unsafe {
            rv_source_call(
                self.vm.as_ptr(),
                ptr::from_mut(&mut call).cast(),
                message.as_ptr().cast(),
                message.len(),
                &mut len,
            )
        };
        let result = if value.is_null() {
            Err(SourceError::SourceError)
        } else {
            let answer = if len > MAX_OUTPUT {
                Err(SourceError::Limit)
            } else {
                let bytes = unsafe { std::slice::from_raw_parts(value.cast::<u8>(), len) };
                match bytes {
                    b"!login_required" => Err(SourceError::LoginRequired),
                    b"!unsupported" => Err(SourceError::Unsupported),
                    b"!offline" => Err(SourceError::Offline),
                    b"!source_error" => Err(SourceError::SourceError),
                    _ => String::from_utf8(bytes.to_owned()).map_err(|_| SourceError::SourceError),
                }
            };
            unsafe { rv_source_release(self.vm.as_ptr(), value) };
            answer
        };
        call.check()?;
        result
    }
}

impl Drop for Engine<'_> {
    fn drop(&mut self) {
        // SAFETY: no pointers into this VM survive execute().
        unsafe { rv_source_free(self.vm.as_ptr()) };
    }
}
