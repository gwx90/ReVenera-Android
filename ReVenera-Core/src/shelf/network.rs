// One cookie store per (source, HTTPS origin). Never let an HTTP redirect
// change the approved origin, or forward credentials to a different host.
use super::{text, Item, Result, SourceCancellation, SourceError, MAX_SCRIPT};
use crate::SourceTransport;
use cookie_store::{serde::json as jar, CookieStore};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
    time::Duration,
};
use ureq::http::{HeaderMap, HeaderName, HeaderValue, Request, Response};
use url::Url;

pub(super) fn https(input: &str) -> Result<Url> {
    let url = Url::parse(input).map_err(|_| "invalid_origin")?;
    if input.len() > 8192
        || url.scheme() != "https"
        || !url.has_host()
        || !url.username().is_empty()
        || url.password().is_some()
        || input.contains(['\\', '\n', '\r', '\t'])
    {
        return Err("invalid_origin");
    }
    Ok(url)
}

pub(super) trait Backend: Send + Sync {
    fn send(&self, req: Request<Vec<u8>>, cancel: &SourceCancellation)
        -> Result<Response<Vec<u8>>>;
}

// Respect administrator-installed CAs on Linux, including private Komga
// servers. Platforms without a system PEM bundle use the bundled WebPKI roots.
fn roots() -> ureq::tls::RootCerts {
    #[cfg(target_os = "linux")]
    for path in [
        "/etc/ssl/certs/ca-certificates.crt",
        "/etc/pki/tls/certs/ca-bundle.crt",
        "/etc/ssl/cert.pem",
    ] {
        if let Ok(bytes) = std::fs::read(path) {
            let certs: Vec<_> = ureq::tls::parse_pem(&bytes)
                .filter_map(|entry| match entry {
                    Ok(ureq::tls::PemItem::Certificate(cert)) => Some(cert),
                    _ => None,
                })
                .collect();
            if !certs.is_empty() {
                return certs.into();
            }
        }
    }
    ureq::tls::RootCerts::WebPki
}

#[derive(Clone)]
struct ImageRequest;
pub(super) struct Http(ureq::Agent);
impl Http {
    pub fn new() -> Self {
        // Use the same ring provider on all slices, including iOS simulators.
        #[allow(deprecated)]
        let tls = ureq::tls::TlsConfig::builder()
            .root_certs(roots())
            .unversioned_rustls_crypto_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .build();
        Self(
            ureq::Agent::config_builder()
                .tls_config(tls)
                .http_status_as_error(false)
                .timeout_global(Some(Duration::from_secs(10)))
                .max_redirects(0)
                .build()
                .into(),
        )
    }
}

fn failure(e: ureq::Error) -> &'static str {
    match e {
        ureq::Error::Timeout(_) => "timeout",
        ureq::Error::BodyExceedsLimit(_) => "limit",
        _ => "offline",
    }
}
impl Backend for Http {
    fn send(
        &self,
        req: Request<Vec<u8>>,
        cancel: &SourceCancellation,
    ) -> Result<Response<Vec<u8>>> {
        if cancel.is_cancelled() {
            return Err("cancelled");
        }
        let limit = if req.extensions().get::<ImageRequest>().is_some() {
            super::media::MAX_IMAGE
        } else {
            MAX_SCRIPT
        };
        let (parts, mut body) = self.0.run(req).map_err(failure)?.into_parts();
        if parts.status.is_redirection() {
            return Err("invalid_origin");
        }
        if cancel.is_cancelled() {
            return Err("cancelled");
        }
        let data = body
            .with_config()
            .limit(limit as u64)
            .read_to_vec()
            .map_err(failure)?;
        if cancel.is_cancelled() {
            return Err("cancelled");
        }
        Ok(Response::from_parts(parts, data))
    }
}

pub(super) fn fetch(
    backend: &dyn Backend,
    url: &Url,
    token: &SourceCancellation,
) -> Result<String> {
    let req = Request::get(url.as_str())
        .body(Vec::new())
        .map_err(|_| "invalid_origin")?;
    let reply = backend.send(req, token)?;
    if !reply.status().is_success() {
        return Err("offline");
    }
    String::from_utf8(reply.into_body()).map_err(|_| "invalid_source")
}

pub(super) struct Transport {
    backend: Arc<dyn Backend>,
    key: String,
    origins: Vec<String>,
    stores: Mutex<HashMap<String, CookieStore>>,
    last: Mutex<Option<&'static str>>,
}
impl Transport {
    pub fn new(backend: Arc<dyn Backend>, item: &Item) -> Result<Self> {
        let mut stores = HashMap::new();
        for (origin, encoded) in &item.session.cookies {
            stores.insert(
                origin.clone(),
                jar::load_all(encoded.as_bytes()).map_err(|_| "storage")?,
            );
        }
        Ok(Self {
            backend,
            key: item.key.clone(),
            origins: item.origins.clone(),
            stores: Mutex::new(stores),
            last: Mutex::default(),
        })
    }
    pub fn snapshot(&self) -> Result<HashMap<String, String>> {
        self.stores
            .lock()
            .map_err(|_| "storage")?
            .iter()
            .map(|(origin, store)| {
                let mut bytes = Vec::new();
                jar::save_incl_expired_and_nonpersistent(store, &mut bytes)
                    .map_err(|_| "storage")?;
                Ok((
                    origin.clone(),
                    String::from_utf8(bytes).map_err(|_| "storage")?,
                ))
            })
            .collect()
    }
    pub fn error(&self, e: SourceError) -> &'static str {
        match e {
            SourceError::Cancelled => "cancelled",
            SourceError::Timeout => "timeout",
            SourceError::Busy => "busy",
            SourceError::Limit => "limit",
            SourceError::InvalidArguments => "invalid_arguments",
            SourceError::LoginRequired => "login_required",
            SourceError::InvalidSource => "invalid_source",
            SourceError::Unsupported => "unsupported",
            _ => self
                .last
                .lock()
                .ok()
                .and_then(|e| *e)
                .unwrap_or("source_error"),
        }
    }
    fn scoped(&self, s: &str) -> Result<Url> {
        let url = https(s)?;
        if !self.origins.contains(&url.origin().ascii_serialization()) {
            return Err("invalid_origin");
        }
        Ok(url)
    }
    pub fn web(&self, website: &str, current: &str, header: &str) -> Result<()> {
        let url = self.scoped(current)?;
        if url.origin() != self.scoped(website)?.origin() {
            return Err("invalid_origin");
        }
        if header.len() > 64 * 1024 || header.contains(['\r', '\n']) {
            return Err("invalid_arguments");
        }
        let mut stores = self.stores.lock().map_err(|_| "storage")?;
        let store = stores
            .entry(url.origin().ascii_serialization())
            .or_default();
        for cookie in header.split(';').map(str::trim).filter(|s| !s.is_empty()) {
            store
                .parse(&format!("{cookie}; Path=/; Secure"), &url)
                .map_err(|_| "invalid_arguments")?;
        }
        Ok(())
    }
    pub fn image(&self, config: &Value, cancel: &SourceCancellation) -> Result<Value> {
        let url = text(config, "url");
        if url.starts_with("data:") {
            return super::media::response(super::media::inline(url)?);
        }
        let req =
            json!({"method":"http", "url":url,"http_method":"GET","headers":config["headers"]});
        self.process(&req, cancel, true)
    }
    fn process(&self, req: &Value, cancel: &SourceCancellation, image: bool) -> Result<Value> {
        let url = self.scoped(text(req, "url"))?;
        let mut stores = self.stores.lock().map_err(|_| "storage")?;
        let store = stores
            .entry(url.origin().ascii_serialization())
            .or_default();
        if text(req, "method") == "cookie" {
            match text(req,"function") {
                "get"=>return Ok(Value::Array(store.get_request_values(&url).map(|(name,value)|
                    json!({"name":name,"value":value,"domain":url.host_str()})).collect())),
                "set"=>for pair in req["cookies"].as_array().ok_or("invalid_arguments")? {
                    let (name,value)=(text(pair,"name"),text(pair,"value"));
                    if name.is_empty() || name.contains([';','=','\r','\n']) || value.contains([';','\r','\n']){return Err("invalid_arguments")}
                    store.parse(&format!("{name}={value}; Secure; Path=/"),&url).map_err(|_|"invalid_arguments")?;
                },
                "delete"=>store.clear(),
                _=>return Err("unsupported"),
            }
            return Ok(Value::Null);
        }
        let method = text(req, "http_method");
        if text(req, "method") != "http"
            || !matches!(method, "GET" | "HEAD" | "POST" | "PUT" | "PATCH" | "DELETE")
        {
            return Err("unsupported");
        }
        let mut headers = HeaderMap::new();
        if let Some(fields) = req["headers"].as_object() {
            if fields.len() > 128 {
                return Err("limit");
            }
            for (name, value) in fields {
                let name =
                    HeaderName::from_bytes(name.as_bytes()).map_err(|_| "invalid_arguments")?;
                if matches!(
                    name.as_str(),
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
                ) {
                    continue;
                }
                let value = value.as_str().ok_or("invalid_arguments")?;
                headers.insert(
                    name,
                    HeaderValue::from_str(value).map_err(|_| "invalid_arguments")?,
                );
            }
        }
        let cookies = store
            .get_request_values(&url)
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ");
        if !cookies.is_empty() && !headers.contains_key("cookie") {
            headers.insert(
                "cookie",
                HeaderValue::from_str(&cookies).map_err(|_| "invalid_arguments")?,
            );
        }
        let data = match &req["data"] {
            Value::Null => vec![],
            Value::String(s) => s.as_bytes().to_vec(),
            v => serde_json::to_vec(v).map_err(|_| "invalid_arguments")?,
        };
        let mut request = Request::builder()
            .method(method)
            .uri(url.as_str())
            .body(data)
            .map_err(|_| "invalid_arguments")?;
        *request.headers_mut() = headers;
        if image {
            request.extensions_mut().insert(ImageRequest);
        }
        // Only retry idempotent reads, never a remote favorite or login POST.
        let retry =
            (request.method() == "GET" && request.body().is_empty()).then(|| request.clone());
        let first = self.backend.send(request, cancel);
        let transient = matches!(first, Err("timeout" | "offline"))
            || matches!(&first, Ok(r) if matches!(r.status().as_u16(),502..=504));
        let reply = match retry {
            Some(again) if transient && !cancel.is_cancelled() => {
                std::thread::sleep(Duration::from_millis(150));
                if cancel.is_cancelled() {
                    return Err("cancelled");
                }
                self.backend.send(again, cancel)?
            }
            _ => first?,
        };
        let status = reply.status().as_u16();
        if status == 401 {
            return Err("login_required");
        }
        let mut response_headers = serde_json::Map::new();
        for (name, value) in reply.headers() {
            if let Ok(value) = value.to_str() {
                if name == "set-cookie" {
                    let _ = store.parse(value, &url);
                }
                response_headers.insert(name.to_string(), json!(value));
            }
        }
        if image {
            if !reply.status().is_success() {
                return Err("source_error");
            }
            drop(stores);
            return super::media::response(reply.into_body());
        }
        let body = if req["bytes"] == true {
            if reply.body().len() > 1 << 20 {
                return Err("limit");
            }
            json!(reply.body())
        } else {
            Value::String(String::from_utf8_lossy(reply.body()).into_owned())
        };
        Ok(json!({"status":status,"headers":response_headers,"body":body}))
    }
}
impl SourceTransport for Transport {
    fn exchange(&self, key: String, input: String, cancel: Arc<SourceCancellation>) -> String {
        if key != self.key || cancel.is_cancelled() {
            return String::new();
        }
        match serde_json::from_str(&input)
            .map_err(|_| "invalid_arguments")
            .and_then(|v| self.process(&v, &cancel, false))
        {
            Ok(v) => v.to_string(),
            Err(e) => {
                if let Ok(mut last) = self.last.lock() {
                    *last = Some(e)
                }
                String::new()
            }
        }
    }
}
