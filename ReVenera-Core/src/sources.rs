//! Opt-in QuickJS-NG host. Each session owns a single source and a single
//! worker. The caller supplies script text and an optional, scoped transport.
mod native;

use serde_json::{json, Value};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    mpsc::{sync_channel, SyncSender},
    Arc, Mutex,
};
use std::thread;

const MAX_INPUT: usize = 4 << 20;
const MAX_OUTPUT: usize = 8 << 20;

#[cfg_attr(feature = "ffi", derive(uniffi::Error))]
#[derive(Debug, Clone, Copy, Eq, PartialEq, thiserror::Error)]
pub enum SourceError {
    #[error("invalid_source")]
    InvalidSource,
    #[error("invalid_arguments")]
    InvalidArguments,
    #[error("unsupported")]
    Unsupported,
    #[error("login_required")]
    LoginRequired,
    #[error("source_error")]
    SourceError,
    #[error("offline")]
    Offline,
    #[error("cancelled")]
    Cancelled,
    #[error("timeout")]
    Timeout,
    #[error("busy")]
    Busy,
    #[error("limit")]
    Limit,
}

type Result<T> = std::result::Result<T, SourceError>;

/// Use one token per operation. Cancellation never has to acquire the VM lock.
#[cfg_attr(feature = "ffi", derive(uniffi::Object))]
#[derive(Default)]
pub struct SourceCancellation(AtomicBool);

#[cfg_attr(feature = "ffi", uniffi::export)]
impl SourceCancellation {
    #[cfg_attr(feature = "ffi", uniffi::constructor)]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn cancel(&self) {
        self.0.store(true, Ordering::Release);
    }

    pub fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
}

/// Only HTTP and cookie messages are forwarded. The host owns origin policy,
/// timeouts, redirect checks and per-source cookie isolation. Return JSON or an
/// empty string on denial/offline. Implementations must honor cancellation.
#[cfg_attr(feature = "ffi", uniffi::export(with_foreign))]
pub trait SourceTransport: Send + Sync {
    fn exchange(
        &self,
        source_key: String,
        request_json: String,
        cancel: Arc<SourceCancellation>,
    ) -> String;
}

struct Request {
    message: String,
    cancel: Arc<SourceCancellation>,
    reply: SyncSender<Result<String>>,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Object))]
pub struct SourceSession {
    metadata: String,
    // One operation at a time. An overlapping or reentrant request receives
    // Busy rather than waiting for a host callback on the same thread.
    sender: Mutex<SyncSender<Request>>,
}

#[cfg_attr(feature = "ffi", uniffi::export)]
impl SourceSession {
    #[cfg_attr(feature = "ffi", uniffi::constructor)]
    pub fn new(
        source_key: String,
        script: String,
        transport: Option<Arc<dyn SourceTransport>>,
    ) -> Result<Arc<Self>> {
        Self::mount(
            source_key,
            script,
            transport,
            Value::Null,
            SourceCancellation::new(),
        )
    }

    pub fn metadata(&self) -> String {
        self.metadata.clone()
    }

    /// Run off the UI thread. The arguments and result are ordinary JSON.
    /// Results remain paired with this session's key, including opaque IDs.
    pub fn call(
        &self,
        operation: String,
        arguments_json: String,
        cancel: Arc<SourceCancellation>,
    ) -> Result<String> {
        if cancel.is_cancelled() {
            return Err(SourceError::Cancelled);
        }
        if arguments_json.len() > MAX_INPUT {
            return Err(SourceError::Limit);
        }
        let args: Vec<Value> =
            serde_json::from_str(&arguments_json).map_err(|_| SourceError::InvalidArguments)?;
        validate(&operation, &args)?;
        self.send(&operation, Value::Array(args), cancel)
    }
}

impl SourceSession {
    // Private to the Rust host. The public B2 interface cannot fetch a session snapshot.
    pub(crate) fn mount(
        source_key: String,
        script: String,
        transport: Option<Arc<dyn SourceTransport>>,
        saved: Value,
        cancel: Arc<SourceCancellation>,
    ) -> Result<Arc<Self>> {
        if source_key.is_empty()
            || source_key == "__proto__"
            || source_key.len() > 256
            || !source_key
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || c == b'_')
            || script.len() > MAX_INPUT
        {
            return Err(SourceError::InvalidSource);
        }
        let (tx, rx) = sync_channel::<Request>(0);
        let (ready, answer) = sync_channel(0);
        thread::Builder::new()
            .name("revenera-source".into())
            .stack_size(4 << 20)
            .spawn(move || {
                let mut vm = match native::Engine::new(&source_key, transport.as_deref()) {
                    Some(vm) => vm,
                    None => {
                        let _ = ready.send(Err(SourceError::SourceError));
                        return;
                    }
                };
                let init = json!({"key":source_key, "script":script, "saved":saved}).to_string();
                let result = vm.execute(&init, cancel).map_err(|e| match e {
                    SourceError::Cancelled
                    | SourceError::Timeout
                    | SourceError::Offline
                    | SourceError::Limit => e,
                    _ => SourceError::InvalidSource,
                });
                let mounted = result.is_ok();
                if ready.send(result).is_err() || !mounted {
                    return;
                }
                while let Ok(request) = rx.recv() {
                    let result = vm.execute(&request.message, request.cancel);
                    if request.reply.send(result).is_err() || vm.has_pending_jobs() {
                        // An interrupted runaway microtask chain cannot be
                        // allowed to run in a subsequent invocation.
                        break;
                    }
                }
            })
            .map_err(|_| SourceError::SourceError)?;
        let metadata = answer.recv().map_err(|_| SourceError::SourceError)??;
        Ok(Arc::new(Self {
            metadata,
            sender: Mutex::new(tx),
        }))
    }

    pub(crate) fn send(
        &self,
        operation: &str,
        args: Value,
        cancel: Arc<SourceCancellation>,
    ) -> Result<String> {
        let message = json!({"operation":operation, "args":args}).to_string();
        let sender = self.sender.try_lock().map_err(|_| SourceError::Busy)?;
        let (reply, result) = sync_channel(0);
        sender
            .send(Request {
                message,
                cancel,
                reply,
            })
            .map_err(|_| SourceError::SourceError)?;
        result.recv().map_err(|_| SourceError::SourceError)?
    }
}

fn validate(operation: &str, args: &[Value]) -> Result<()> {
    let text = |v: &Value| v.as_str().is_some_and(|s| !s.trim().is_empty());
    let page = |v: &Value| {
        v.as_i64()
            .is_some_and(|n| (1..=i32::MAX as i64).contains(&n))
    };
    let cursor = |v: &Value| v.is_null() || v.is_string();
    let valid = match operation {
        "isLogged" | "account.logout" => args.is_empty(),
        "account.login" => args.len() == 2 && args.iter().all(Value::is_string),
        "comic.loadInfo" => matches!(args, [id] if text(id)),
        "comic.loadEp" => matches!(args, [id, ep] if text(id) && (ep.is_null() || text(ep))),
        "search.load" | "search.loadNext" => matches!(args, [term, options, position]
            if term.is_string() && options.as_array().is_some_and(|a| a.iter().all(Value::is_string))
            && if operation == "search.load" { page(position) } else { cursor(position) }),
        "categoryComics.ranking.load" | "categoryComics.ranking.loadWithNext" => {
            matches!(args, [period, position] if text(period) && if operation.ends_with(".load") { page(position) } else { cursor(position) })
        }
        _ => return Err(SourceError::Unsupported),
    };
    valid.then_some(()).ok_or(SourceError::InvalidArguments)
}
