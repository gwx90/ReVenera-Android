//! Rules shared by the platform QuickJS adapter and the portable host. These
//! functions do not link another VM, open a file, or send a network request.
use semver::Version;
use serde_json::Value;
use std::cmp::Ordering;

const APP_VERSION: &str = "1.6.5";

pub(crate) fn valid_source_key(key: &str) -> bool {
    !key.is_empty()
        && key.len() <= 256
        && key != "__proto__"
        && key.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
}

// Android historically treats the hotfix for a release as newer than that
// release. Old catalog entries may use '.hotfix' instead of '-hotfix'.
pub(crate) fn version(value: &str) -> Option<Version> {
    let v = value.strip_prefix('v').unwrap_or(value);
    let mut parts = v.splitn(4, '.');
    let dotted = parts
        .by_ref()
        .take(3)
        .all(|p| p.bytes().all(|b| b.is_ascii_digit()));
    if let Some(suffix) = parts.next().filter(|_| dotted) {
        let prefix = v.strip_suffix(suffix)?.strip_suffix('.')?;
        Version::parse(&format!("{prefix}-{suffix}")).ok()
    } else {
        Version::parse(v).ok()
    }
}

fn precedence(a: &Version, b: &Version) -> Ordering {
    (a.major, a.minor, a.patch, a.pre.as_str() == "hotfix")
        .cmp(&(b.major, b.minor, b.patch, b.pre.as_str() == "hotfix"))
        .then_with(|| a.cmp_precedence(b))
}

fn display_version(value: &str) -> Option<Version> {
    version(value).or_else(|| {
        let (major, minor) = value.split_once('.')?;
        (major.parse::<u64>().is_ok() && minor.parse::<u64>().is_ok())
            .then(|| version(&format!("{value}.0")))
            .flatten()
    })
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_newer(newer: String, older: String) -> bool {
    display_version(&newer)
        .zip(display_version(&older))
        .is_some_and(|(a, b)| precedence(&a, &b).is_gt())
}

pub(crate) fn app_accepts(minimum: &str) -> bool {
    minimum.is_empty()
        || version(minimum)
            .is_some_and(|floor| !precedence(&floor, &version(APP_VERSION).unwrap()).is_gt())
}

/// Check BOTH floors on a catalog update. A manual edit of the same version
/// is valid. Its content digest must still invalidate old work.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_install(
    key: String,
    candidate: String,
    minimum_app: String,
    installed_key: Option<String>,
    installed_version: Option<String>,
    catalog_key: Option<String>,
    catalog_version: Option<String>,
) -> Option<String> {
    if !valid_source_key(&key)
        || [installed_key, catalog_key]
            .into_iter()
            .flatten()
            .any(|k| k != key)
    {
        return Some("wrong_source".into());
    }
    let Some(next) = version(&candidate) else {
        return Some("invalid_source".into());
    };
    for floor in [installed_version, catalog_version].into_iter().flatten() {
        let Some(old) = version(&floor) else {
            return Some("invalid_source".into());
        };
        if precedence(&next, &old).is_lt() {
            return Some("older_version".into());
        }
    }
    (!app_accepts(&minimum_app)).then(|| "app_version".into())
}

/// Return only a stable error code. The arguments may include credentials.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_request_error(operation: String, arguments_json: String) -> Option<String> {
    if arguments_json.len() > 4 << 20 {
        return Some("limit".into());
    }
    let Ok(args) = serde_json::from_str::<Vec<Value>>(&arguments_json) else {
        return Some("invalid_arguments".into());
    };
    validate(&operation, &args).err().map(String::from)
}

pub(crate) fn validate(operation: &str, args: &[Value]) -> Result<(), &'static str> {
    let text = |v: &Value| v.as_str().is_some_and(|s| !crate::rules::blank(s));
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
        _ => return Err("unsupported"),
    };
    valid.then_some(()).ok_or("invalid_arguments")
}

pub(crate) const MEDIA_FIELDS: [&str; 3] = ["account", "_localStorage", "settings"];

/// A native adapter may own credentials and script objects. Only the kinds
/// of fields touched, not their values, cross this decision boundary.
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq)]
pub struct SourceWrite {
    pub clear_session: bool,
    pub rotate_media: bool,
    pub account: String,
}

/// The handle must still belong to the mounting or account transaction
/// which began the operation. Rejected callbacks must publish nothing.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_write(
    action: String,
    expected: String,
    current: String,
    accepted: bool,
    fields: Vec<String>,
) -> Option<SourceWrite> {
    if expected.is_empty() || expected != current || !accepted {
        return None;
    }
    let account = match action.as_str() {
        "login" => "credentials",
        "cookies" | "web" => "marker",
        "logout" | "expired" => "delete",
        "data" | "init" | "setting" => "keep",
        _ => return None,
    };
    let clear_session = account != "keep";
    let rotate_media = clear_session
        || action == "setting"
        || fields.iter().any(|s| MEDIA_FIELDS.contains(&s.as_str()));
    Some(SourceWrite {
        clear_session,
        rotate_media,
        account: account.into(),
    })
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_relogin(
    operation: String,
    expired: bool,
    password_login: bool,
    retried: bool,
) -> bool {
    expired
        && password_login
        && !retried
        && !operation.is_empty()
        && !matches!(
            operation.split('.').next(),
            Some(
                "account"
                    | "loadData"
                    | "saveData"
                    | "deleteData"
                    | "#cookies"
                    | "#web"
                    | "#setting"
                    | "#snapshot"
            )
        )
}
