// One cookie store per (source, HTTPS origin). Never let an HTTP redirect
// change the approved origin, or forward credentials to a different host.
use super::{text, Item, Result, SourceCancellation, SourceError, MAX_SCRIPT};
use crate::SourceTransport;
use cookie_store::{serde::json as jar, CookieStore};
use serde_json::{json, Value};
use std::io::Read;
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

/// Trusted host adapter. Send one request without automatic redirects, retries
/// or an ambient cookie jar. Only stable error codes may cross the boundary.
pub trait Backend: Send + Sync {
    /// Stream a book without buffering a whole response in the HTTP adapter.
    /// In-memory backends can use their normal fixture responses.
    fn open_archive(
        &self,
        request: Request<Vec<u8>>,
        cancel: &SourceCancellation,
    ) -> Result<Response<Box<dyn Read + Send>>> {
        self.send(request, cancel).map(|reply| {
            reply.map(|bytes| Box::new(std::io::Cursor::new(bytes)) as Box<dyn Read + Send>)
        })
    }

    fn configure(&self, _req: &Value) -> Result<Value> {
        Err("unsupported")
    }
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
struct Configuration {
    agent: ureq::Agent,
    offline: bool,
    timeout: u64,
}
pub(super) struct Http(Mutex<Configuration>);
impl Http {
    pub fn new() -> Self {
        Self(Mutex::new(Configuration {
            agent: Self::agent(10),
            offline: false,
            timeout: 10,
        }))
    }
    fn agent(seconds: u64) -> ureq::Agent {
        // Use the same ring provider on all slices, including iOS simulators.
        #[allow(deprecated)]
        let tls = ureq::tls::TlsConfig::builder()
            .root_certs(roots())
            .unversioned_rustls_crypto_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .build();
        ureq::Agent::config_builder()
            .tls_config(tls)
            .http_status_as_error(false)
            .timeout_global(Some(Duration::from_secs(seconds)))
            .max_redirects(0)
            .build()
            .into()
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
    fn open_archive(
        &self,
        req: Request<Vec<u8>>,
        cancel: &SourceCancellation,
    ) -> Result<Response<Box<dyn Read + Send>>> {
        if cancel.is_cancelled() {
            return Err("cancelled");
        }
        let (agent, timeout) = {
            let state = self.0.lock().map_err(|_| "storage")?;
            if state.offline {
                return Err("offline");
            }
            (
                state.agent.clone(),
                Some(Duration::from_secs(state.timeout)),
            )
        };
        // Bound connection and idle time while allowing a large, progressing book.
        let req = agent
            .configure_request(req)
            .timeout_global(None)
            .timeout_resolve(timeout)
            .timeout_connect(timeout)
            .timeout_recv_response(timeout)
            .timeout_per_read(timeout)
            .timeout_per_write(timeout)
            .build();
        let reply = agent.run(req).map_err(failure)?;
        if reply.status().is_redirection() {
            return Err("invalid_origin");
        }
        Ok(reply.map(|body| Box::new(body.into_reader()) as Box<dyn Read + Send>))
    }

    fn configure(&self, req: &Value) -> Result<Value> {
        let mut state = self.0.lock().map_err(|_| "storage")?;
        let offline = if req["offline"].is_null() {
            state.offline
        } else {
            req["offline"].as_bool().ok_or("invalid_arguments")?
        };
        let timeout = if req["timeout"].is_null() {
            state.timeout
        } else {
            req["timeout"]
                .as_u64()
                .filter(|v| matches!(*v, 5 | 10 | 20 | 30))
                .ok_or("invalid_arguments")?
        };
        if state.timeout != timeout {
            state.agent = Self::agent(timeout);
        }
        state.offline = offline;
        state.timeout = timeout;
        Ok(json!({"offline":offline,"timeout":timeout}))
    }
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
        let agent = {
            let state = self.0.lock().map_err(|_| "storage")?;
            if state.offline {
                return Err("offline");
            }
            state.agent.clone()
        };
        let (parts, mut body) = agent.run(req).map_err(failure)?.into_parts();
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
        if !crate::source_web_allowed(website.into(), current.into(), None) {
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
    pub(super) fn archive(
        &self,
        address: &str,
        offset: u64,
        cancel: &SourceCancellation,
    ) -> Result<Response<Box<dyn Read + Send>>> {
        let url = self.scoped(address)?;
        let mut request = Request::get(url.as_str()).header("Accept-Encoding", "identity");
        if offset > 0 {
            request = request.header("Range", format!("bytes={offset}-"));
        }
        if let Some(store) = self
            .stores
            .lock()
            .map_err(|_| "storage")?
            .get(&url.origin().ascii_serialization())
        {
            let cookies = store
                .get_request_values(&url)
                .map(|(k, v)| format!("{k}={v}"))
                .collect::<Vec<_>>()
                .join("; ");
            if !cookies.is_empty() {
                request = request.header("Cookie", cookies);
            }
        }
        self.backend
            .open_archive(request.body(vec![]).map_err(|_| "invalid_origin")?, cancel)
    }
    pub fn image(&self, config: &Value, cancel: &SourceCancellation) -> Result<Vec<u8>> {
        let headers =
            serde_json::from_value(config["headers"].clone()).map_err(|_| "invalid_arguments")?;
        let plan = crate::media_request(
            text(config, "url").into(),
            text(config, "method").into(),
            headers,
            !config["data"].is_null(),
            config["json"] == true,
        )
        .ok_or("invalid_arguments")?;
        if let Some(bytes) = plan.inline_bytes {
            return Ok(bytes);
        }
        let req = json!({"method":"http", "url":plan.url, "http_method":plan.method,
            "headers":plan.headers, "data":config["data"], "binary":config["binary"]});
        let mut bytes = Vec::new();
        self.process(&req, cancel, Some(&mut bytes))?;
        Ok(bytes)
    }
    fn process(
        &self,
        req: &Value,
        cancel: &SourceCancellation,
        image: Option<&mut Vec<u8>>,
    ) -> Result<Value> {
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
                if crate::source_media::transport_header(name.as_str()) {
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
            Value::String(s) if image.is_some() && req["binary"] == true => {
                use base64::{engine::general_purpose::STANDARD, Engine};
                STANDARD.decode(s).map_err(|_| "invalid_arguments")?
            }
            Value::String(s) => s.as_bytes().to_vec(),
            v => serde_json::to_vec(v).map_err(|_| "invalid_arguments")?,
        };
        let mut request = Request::builder()
            .method(method)
            .uri(url.as_str())
            .body(data)
            .map_err(|_| "invalid_arguments")?;
        *request.headers_mut() = headers;
        if image.is_some() {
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
        if let Some(bytes) = image {
            if !reply.status().is_success() {
                return Err("source_error");
            }
            *bytes = reply.into_body();
            return Ok(Value::Null);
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
            .and_then(|v| self.process(&v, &cancel, None))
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

// WebDAV credentials belong to one user-specified file. This path never
// enters the source runtime, cookie jars, request logs or redirect handling.
pub(super) fn dav(
    backend: &dyn Backend,
    req: &Value,
    content: String,
    push: bool,
    token: &SourceCancellation,
) -> Result<(String, String)> {
    use base64::{engine::general_purpose::STANDARD, Engine};
    use ureq::http::header;
    let url = https(text(req, "url"))?;
    if url.query().is_some() || url.fragment().is_some() || url.path().ends_with('/') {
        return Err("invalid_origin");
    }
    fn strong(tag: &str) -> bool {
        (2..=512).contains(&tag.len())
            && tag.starts_with('"')
            && tag.ends_with('"')
            && tag.as_bytes()[1..tag.len() - 1]
                .iter()
                .all(|b| *b == 33 || (35..=126).contains(b))
    }
    let mut request = if push {
        let tag = text(req, "etag");
        let put = Request::put(url.as_str())
            .header(header::CONTENT_TYPE, "application/json; charset=utf-8");
        if tag.is_empty() {
            put.header(header::IF_NONE_MATCH, "*")
        } else if strong(tag) {
            put.header(header::IF_MATCH, tag)
        } else {
            return Err("conflict");
        }
    } else {
        Request::get(url.as_str())
    };
    let user = text(req, "username");
    let pass = text(req, "password");
    if !(user.is_empty() && pass.is_empty()) {
        if user.is_empty()
            || user.contains(':')
            || user.len() + pass.len() > 8192
            || user.chars().chain(pass.chars()).any(char::is_control)
        {
            return Err("invalid_arguments");
        }
        let mut auth = HeaderValue::from_str(&format!(
            "Basic {}",
            STANDARD.encode(format!("{user}:{pass}"))
        ))
        .map_err(|_| "invalid_arguments")?;
        auth.set_sensitive(true);
        request = request.header(header::AUTHORIZATION, auth);
    }
    let request = request
        .extension(ImageRequest)
        .body(content.into_bytes())
        .map_err(|_| "invalid_origin")?;
    let response = backend.send(request, token)?;
    match response.status().as_u16() {
        200 | 201 | 204 => {}
        401 | 403 => return Err("login_failed"),
        409 | 412 => return Err("conflict"),
        404 => return Err("not_found"),
        300..=399 => return Err("invalid_origin"),
        _ => return Err("offline"),
    }
    let tag = response
        .headers()
        .get(header::ETAG)
        .and_then(|v| v.to_str().ok())
        .filter(|s| strong(s))
        .unwrap_or_default()
        .to_owned();
    let data = if push {
        String::new()
    } else {
        String::from_utf8(response.into_body()).map_err(|_| "invalid_arguments")?
    };
    Ok((tag, data))
}
