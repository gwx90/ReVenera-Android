//! Image identity and request policy. These functions have no access to a
//! cookie jar, a VM, the network or the host's platform image decoder.
use base64::{engine::general_purpose::STANDARD, Engine};
use sha2::{Digest, Sha256};
use std::collections::HashMap;

fn fingerprint(value: impl serde::Serialize) -> String {
    let bytes = serde_json::to_vec(&value).expect("serializable image fields");
    format!("{:x}", Sha256::digest(bytes))
}

/// A signed URL, local path or opaque script token must not itself become a
/// cache key. A missing episode and an empty identifier are distinct.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn media_cache_key(
    source: Option<String>,
    comic: Option<String>,
    chapter: Option<String>,
    thumbnail: bool,
    image: String,
) -> String {
    fingerprint((
        "revenera.image.v1",
        source,
        comic,
        chapter,
        thumbnail,
        image,
    ))
}

/// The host supplies an opaque session generation, never credentials. Disk
/// cache metadata and unverified memory/in-flight hits use the same scope.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn media_scope_key(key: String, script: String, session: String) -> String {
    fingerprint(("revenera.image.scope.v1", key, script, session))
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq)]
pub struct MediaSprite {
    pub original: String,
    pub left: i32,
    pub right: i32,
    pub top: i32,
    pub bottom: i32,
}

/// Only valid, terminal sprite coordinates share a single original.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn media_sprite(image: String) -> Option<MediaSprite> {
    fn range(value: &str) -> Option<(i32, i32)> {
        let (lo, hi) = value.split_once('-')?;
        let number = |n: &str| {
            n.bytes()
                .all(|c| c.is_ascii_digit())
                .then(|| n.parse::<i32>().ok())?
        };
        let (lo, hi) = (number(lo)?, number(hi)?);
        (lo < hi).then_some((lo, hi))
    }
    let (original, suffix) = image.rsplit_once("@x=")?;
    let (x, y) = suffix.split_once("&y=")?;
    let (left, right) = range(x)?;
    let (top, bottom) = range(y)?;
    Some(MediaSprite {
        original: original.into(),
        left,
        right,
        top,
        bottom,
    })
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct MediaRequest {
    pub url: String,
    pub method: String,
    pub headers: HashMap<String, String>,
    pub inline_bytes: Option<Vec<u8>>,
}

/// The script can provide the media endpoint and content headers. Framing,
/// proxies, compression and connection management belong to the HTTP client.
pub(crate) fn transport_header(name: &str) -> bool {
    matches!(
        name,
        "host"
            | "connection"
            | "content-length"
            | "transfer-encoding"
            | "proxy-authorization"
            | "proxy-connection"
            | "upgrade"
            | "te"
            | "trailer"
            | "expect"
            | "accept-encoding"
            | "cache-time"
    )
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn media_request(
    mut url: String,
    method: String,
    headers: HashMap<String, String>,
    has_body: bool,
    json_body: bool,
) -> Option<MediaRequest> {
    if url.starts_with("//") {
        url.insert_str(0, "https:");
    }
    let method = method.to_ascii_uppercase();
    if url.starts_with("data:") {
        let (mime, body) = url.split_once(',')?;
        if method != "GET"
            || has_body
            || json_body
            || body.len() > 24 << 20
            || !matches!(
                mime,
                "data:image/png;base64"
                    | "data:image/jpeg;base64"
                    | "data:image/webp;base64"
                    | "data:image/gif;base64"
            )
        {
            return None;
        }
        let bytes = STANDARD.decode(body).ok()?;
        if bytes.len() > 16 << 20 {
            return None;
        }
        return Some(MediaRequest {
            url: String::new(),
            method,
            headers: HashMap::new(),
            inline_bytes: Some(bytes),
        });
    }
    // Android applies its OS cleartext policy in OkHttp. The portable host
    // additionally requires HTTPS and a previously approved exact origin.
    let authority = url
        .strip_prefix("https://")
        .or_else(|| url.strip_prefix("http://"))?
        .split(['/', '?', '#'])
        .next()?;
    if authority.is_empty()
        || authority.contains('@')
        || authority.contains(char::is_whitespace)
        || url.contains(['\\', '\n', '\r', '\t', '\0'])
        || headers.len() > 128
    {
        return None;
    }
    if !matches!(method.as_str(), "GET" | "POST" | "PATCH" | "PUT" | "DELETE")
        || (has_body && method == "GET")
        || (json_body && !has_body)
    {
        return None;
    }
    let mut clean = HashMap::new();
    for (key, value) in headers {
        let name = key.to_ascii_lowercase();
        if name.is_empty()
            || !name
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"!#$%&'*+-.^_`|~".contains(&c))
            || value.bytes().any(|c| (c < 32 && c != b'\t') || c == 127)
        {
            return None;
        }
        if !transport_header(&name) && clean.insert(name, value).is_some() {
            // Ambiguous case variants cannot depend on map iteration order.
            return None;
        }
    }
    if json_body {
        clean
            .entry("content-type".into())
            .or_insert_with(|| "application/json".into());
    }
    Some(MediaRequest {
        url,
        method,
        headers: clean,
        inline_bytes: None,
    })
}

/// A new attempt must be explicitly supplied by the source's onLoadFailed
/// callback. This is separate from transport retries for idempotent reads.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn media_retry(attempt: i32) -> bool {
    (0..5).contains(&attempt)
}
