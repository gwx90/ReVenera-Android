//! F4 source management. UI clients share one shelf per profile. An action
//! runs against a private copy of its source and publishes only if still current.
mod browse;
mod catalog;
mod daily;
mod dav;
mod labels;
mod media;
mod network;
mod personal;
mod storage;

use crate::{SourceCancellation, SourceError, SourceSession};
pub use network::Backend as SourceNetwork;
use network::{Backend, Http, Transport};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
pub use storage::SourceRegistryStore;
use storage::Vault;
pub use ureq::http::{Request as SourceHttpRequest, Response as SourceHttpResponse};

type Result<T> = std::result::Result<T, &'static str>;
const MAX_SCRIPT: usize = 4 << 20;
const LIMIT: usize = 64 << 20;

fn text<'a>(req: &'a Value, field: &str) -> &'a str {
    req[field].as_str().unwrap_or_default()
}

#[derive(Clone, Default, Serialize, Deserialize)]
struct Item {
    key: String,
    name: String,
    version: String,
    url: String,
    builtin: String,
    server: String,
    script: String,
    origins: Vec<String>,
    enabled: bool,
    granted: bool,
    login: bool,
    cookies: Vec<String>,
    website: String,
    register: String,
    ranking: Vec<String>,
    search: bool,
    // v1 registries predate direct lookup. Probe existing external scripts
    // lazily without running untrusted code while opening a library.
    #[serde(default)]
    direct: Option<bool>,
    #[serde(default)]
    tag_suggestions: bool,
    #[serde(default)]
    tag_callback: bool,
    // An opaque lifetime for search pages, never derived from credentials.
    #[serde(skip)]
    session_id: String,
    sealed: String,
    #[serde(skip)]
    session: Session,
}

#[derive(Clone, Default, PartialEq, Serialize, Deserialize)]
struct Session {
    data: Value,
    cookies: HashMap<String, String>,
    #[serde(default)]
    preferences: HashMap<String, Value>,
}

impl Session {
    // Cookies and per-chapter counters change routinely during reads. Only
    // actual changes to the session identity should invalidate other tickets.
    fn changed_media_fields(&self, previous: &Session) -> Vec<String> {
        crate::source_host::MEDIA_FIELDS
            .into_iter()
            .filter(|key| self.data[*key] != previous.data[*key])
            .map(String::from)
            .collect()
    }

    // Only preferences explicitly saved by the user survive a logout.
    fn reset(&mut self) {
        self.cookies.clear();
        self.data = if self.preferences.is_empty() {
            Value::Null
        } else {
            json!({"settings":self.preferences})
        };
    }
}

impl Item {
    fn logged(&self) -> bool {
        !self.session.data["account"].is_null()
    }

    fn script_digest(&self) -> String {
        use sha2::{Digest, Sha256};
        if self.builtin.is_empty() {
            return format!("{:x}", Sha256::digest(self.script.as_bytes()));
        }
        // Bundled sources have no stored script. A server change, including
        // a different Komga base path on the same host, invalidates open forms.
        let mut digest = Sha256::new();
        digest.update(catalog::script(self, true).unwrap_or_default());
        digest.update([0]);
        digest.update(&self.server);
        format!("{:x}", digest.finalize())
    }

    fn summary(&self) -> Value {
        json!({
            "key":self.key, "name":self.name, "version":self.version, "url":self.url,
            "enabled":self.enabled, "granted":self.granted, "logged":self.logged(),
            "login":self.login, "cookies":self.cookies, "website":self.website,
            "register":self.register, "ranking":self.ranking, "search":self.search,
            "builtin":self.builtin, "origins":self.origins,
            "tagSuggestions": self.tag_suggestions,
            "direct":self.direct.unwrap_or(self.builtin.is_empty() || self.builtin == "xkcd"),
            "sessionId":self.session_id, "scriptDigest":self.script_digest()
        })
    }

    fn visible(&self, external: bool) -> bool {
        external || matches!(self.builtin.as_str(), "xkcd" | "komga")
    }
}

#[derive(Clone, Serialize, Deserialize)]
struct Registry {
    version: u32,
    selected: String,
    items: Vec<Item>,
}

impl Registry {
    fn lookup(&self, key: &str, external: bool) -> Result<usize> {
        self.items
            .iter()
            .position(|x| x.key == key && x.visible(external))
            .ok_or("no_source")
    }
    fn select_available(&mut self, external: bool) {
        let available = |item: &&Item| item.enabled && item.visible(external);
        if !self
            .items
            .iter()
            .filter(available)
            .any(|item| item.key == self.selected)
        {
            self.selected = self
                .items
                .iter()
                .find(available)
                .map(|i| i.key.clone())
                .unwrap_or_default();
        }
    }
}

struct Inner {
    review: Option<dav::Review>,
    registry: Registry,
    media: media::References,
    pending: HashMap<String, Item>,
    active: HashMap<String, Arc<SourceCancellation>>,
}

impl Inner {
    fn begin(&mut self, key: &str) -> Arc<SourceCancellation> {
        let token = SourceCancellation::new();
        self.cancel(key);
        self.active.insert(key.to_owned(), token.clone());
        token
    }

    fn cancel(&mut self, key: &str) {
        // An empty key interrupts active foreground operations (including
        // a running DAV transfer), e.g. during a refresh of the library.
        // Only an explicit sync cancellation revokes a completed review.
        if key == "@sync" {
            self.review = None;
        }
        self.cancel_requests(key, !key.is_empty());
    }
    fn cancel_requests(&mut self, key: &str, include_work: bool) {
        let prefix = format!("@read:{key}:");
        let background = format!("@work:{key}:");
        self.active.retain(|k, token| {
            if (key.is_empty() && !k.starts_with("@work:"))
                || k == key
                || k.starts_with(&prefix)
                || (include_work && k.starts_with(&background))
            {
                token.cancel();
                return false;
            }
            true
        });
    }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Object))]
pub struct SourceShelf {
    vault: Vault,
    personal: personal::Store,
    external: bool,
    inner: Mutex<Inner>,
    backend: Arc<dyn Backend>,
}

#[cfg_attr(feature = "ffi", uniffi::export)]
impl SourceShelf {
    #[cfg_attr(feature = "ffi", uniffi::constructor)]
    pub fn new(
        directory: String,
        external: bool,
        vault_key: Vec<u8>,
    ) -> std::result::Result<Arc<Self>, SourceError> {
        let directory = std::path::PathBuf::from(directory);
        let store = Arc::new(storage::FileStore(directory.join("registry.json")));
        Self::with_adapters(directory, external, vault_key, store, Arc::new(Http::new()))
    }

    /// All errors are stable codes. Never propagate credentials, URLs or script diagnostics.
    pub fn perform(&self, request_json: String) -> String {
        // A 16 MiB folder can expand when escaped inside the transport envelope.
        let result = if request_json.len() > 40 << 20 {
            Err("limit")
        } else {
            serde_json::from_str(&request_json)
                .map_err(|_| "invalid_arguments")
                .and_then(|req| {
                    if request_json.len() > 2 * MAX_SCRIPT
                        && !matches!(
                            text(&req, "op"),
                            "importFolder"
                                | "backupApply"
                                | "backupExport"
                                | "backupInspect"
                                | "syncPush"
                        )
                    {
                        return Err("limit");
                    }
                    self.execute(&req)
                })
        };
        match result {
            Ok(value) => json!({"ok":true, "data":value}),
            Err(error) => json!({"ok":false, "error":error}),
        }
        .to_string()
    }

    pub fn cancel(&self, key: String) {
        if let Ok(mut inner) = self.inner.lock() {
            inner.cancel(&key)
        }
    }
}

impl SourceShelf {
    /// The profile still owns its local collection and downloads. Source
    /// storage and transport can independently be supplied by a native host.
    pub fn with_adapters(
        directory: std::path::PathBuf,
        external: bool,
        vault_key: Vec<u8>,
        store: Arc<dyn SourceRegistryStore>,
        backend: Arc<dyn SourceNetwork>,
    ) -> std::result::Result<Arc<Self>, SourceError> {
        if directory.as_os_str().is_empty() {
            return Err(SourceError::SourceError);
        }
        std::fs::create_dir_all(&directory).map_err(|_| SourceError::SourceError)?;
        let vault = Vault::open(store, vault_key).map_err(|_| SourceError::SourceError)?;
        let mut registry = vault.read().map_err(|_| SourceError::SourceError)?;
        registry.select_available(external);
        Ok(Arc::new(Self {
            external,
            personal: personal::Store::new(directory.join("personal")),
            vault,
            backend,
            inner: Mutex::new(Inner {
                review: None,
                registry,
                media: media::References::default(),
                pending: HashMap::new(),
                active: HashMap::new(),
            }),
        }))
    }

    fn summary(&self, registry: &Registry) -> Value {
        let items: Vec<_> = registry
            .items
            .iter()
            .filter(|i| i.visible(self.external))
            .map(Item::summary)
            .collect();
        json!({"items":items,"selected": registry.selected,"external":self.external,"persistent":self.vault.persistent()})
    }

    fn save(&self, inner: &mut Inner, mut registry: Registry) -> Result<Value> {
        registry.select_available(self.external);
        self.vault.write(&registry)?;
        inner.registry = registry;
        Ok(self.summary(&inner.registry))
    }

    fn execute(&self, req: &Value) -> Result<Value> {
        let op = text(req, "op");
        let key = text(req, "key");
        if matches!(
            op,
            "backupExport" | "backupInspect" | "backupApply" | "syncPush" | "syncPull"
        ) {
            return self.backup_request(req);
        }
        if op == "homeDaily" {
            return self.home_daily(req);
        }
        if op == "networkOptions" {
            let policy = self.backend.configure(req)?;
            if policy["offline"] == true {
                let mut inner = self.inner.lock().map_err(|_| "storage")?;
                for (_, token) in inner.active.drain() {
                    token.cancel();
                }
            }
            return Ok(policy);
        }
        if personal::handles(op) || (op == "image" && text(req, "url").starts_with("offline:")) {
            return self.personal_request(req);
        }
        let mut inner = self.inner.lock().map_err(|_| "storage")?;
        match op {
            "state" => return Ok(self.summary(&inner.registry)),
            "updates" => {
                if !self.external {
                    return Err("denied");
                }
                let installed: Vec<_> = inner
                    .registry
                    .items
                    .iter()
                    .filter(|i| i.enabled && i.builtin.is_empty() && !i.url.is_empty())
                    .map(|i| (i.key.clone(), i.url.clone(), i.version.clone()))
                    .collect();
                let token = inner.begin("@updates");
                drop(inner);
                let result = catalog::updates(self.backend.as_ref(), installed, &token);
                self.finish("@updates", &token).map(drop)?;
                return result;
            }
            "prepare" | "catalog" => {
                if !self.external && (op == "catalog" || text(req, "builtin").is_empty()) {
                    return Err("denied");
                }
                let token = inner.begin(&format!("@{op}"));
                drop(inner);
                return self.acquire(req, token);
            }
            "commit" => {
                let mut item = inner.pending.remove(text(req, "ticket")).ok_or("stale")?;
                if let Some(origins) = req.get("origins") {
                    if item.builtin.is_empty() {
                        item.origins = catalog::approved(origins)?;
                    }
                }
                inner.pending.retain(|_, i| i.key != item.key);
                let token = inner.begin(&item.key);
                drop(inner);
                return self.install(item, token, text(req, "uiLanguage"));
            }
            _ => {}
        }
        if !self.external && matches!(op, "script" | "settings" | "setting") {
            return Err("denied");
        }
        let index = inner.registry.lookup(key, self.external)?;
        // Web and other forms may outlive an update in a different window.
        // Check the code identity under the same lock as the session snapshot.
        if let Some(expected) = req.get("scriptDigest") {
            if expected.as_str() != Some(&inner.registry.items[index].script_digest()) {
                return Err("stale");
            }
        }
        if !req["sessionId"].is_null()
            && req["sessionId"].as_str() != Some(&inner.registry.items[index].session_id)
        {
            return Err("stale");
        }
        if matches!(op, "script" | "settings" | "setting")
            && !inner.registry.items[index].builtin.is_empty()
        {
            return Err("unsupported");
        }
        if op == "script" {
            return Ok(json!({"script":inner.registry.items[index].script}));
        }
        if matches!(
            op,
            "browseInfo"
                | "direct"
                | "suggest"
                | "tagInput"
                | "tagTarget"
                | "feed"
                | "detail"
                | "pages"
                | "archives"
                | "image"
                | "remoteFolders"
                | "remoteFavorite"
                | "remoteList"
                | "remoteCreate"
                | "remoteDelete"
        ) {
            if !inner.registry.items[index].enabled {
                return Err("disabled");
            }
            return self.browse(inner, index, req, false);
        }
        let mut registry = inner.registry.clone();
        let item = &mut registry.items[index];
        if !item.enabled && !matches!(op, "enable" | "remove" | "logout") {
            return Err("disabled");
        }
        match op {
            "select" => {
                if registry.selected != key {
                    if !registry.selected.is_empty() {
                        inner.cancel_requests(&registry.selected, false);
                    }
                    registry.selected = key.into();
                }
            }
            "enable" | "grant" => {
                let value = req["value"].as_bool().ok_or("invalid_arguments")?;
                if op == "enable" {
                    item.enabled = value;
                } else {
                    item.granted = value;
                }
                if !value {
                    inner.cancel("@updates");
                    inner.cancel(key);
                    inner.media.revoke(key);
                    item.granted = false;
                    inner.pending.retain(|_, i| i.key != key);
                }
            }
            "remove" => {
                inner.cancel("@updates");
                inner.cancel(key);
                inner.pending.retain(|_, i| i.key != key);
                inner.media.revoke(key);
                registry.items.remove(index);
            }
            "logout" => {
                inner.cancel(key);
                inner.media.revoke(key);
                let mut old = item.clone();
                item.session.reset();
                item.session_id = storage::ticket()?;
                self.vault.seal(item)?;
                let state = self.save(&mut inner, registry)?;
                drop(inner);
                // Invalidate local data first, even if the service is down.
                if old.enabled && old.logged() {
                    let _ = self.run(&mut old, req, SourceCancellation::new());
                }
                return Ok(state);
            }
            "probe" | "rank" | "login" | "cookies" | "web" | "settings" | "setting" => {
                if op == "rank" && !item.granted {
                    return Err("denied");
                }
                let mut copy = item.clone();
                let token = inner.begin(key);
                drop(inner);
                return self.request(&mut copy, req, token);
            }
            _ => return Err("unsupported"),
        }
        self.save(&mut inner, registry)
    }

    fn finish(
        &self,
        key: &str,
        token: &Arc<SourceCancellation>,
    ) -> Result<std::sync::MutexGuard<'_, Inner>> {
        let mut inner = self.inner.lock().map_err(|_| "storage")?;
        if token.is_cancelled() || !inner.active.get(key).is_some_and(|t| Arc::ptr_eq(t, token)) {
            return Err("cancelled");
        }
        inner.active.remove(key);
        Ok(inner)
    }

    fn acquire(&self, req: &Value, token: Arc<SourceCancellation>) -> Result<Value> {
        let op = text(req, "op");
        let job = format!("@{op}");
        if op == "catalog" {
            let output = catalog::list(self.backend.as_ref(), text(req, "url"), &token);
            self.finish(&job, &token).map(drop)?;
            return output;
        }
        let result = catalog::prepare(self.backend.as_ref(), req, &token);
        let mut inner = self.finish(&job, &token)?;
        let item = result?;
        let update = inner.registry.lookup(&item.key, self.external).is_ok();
        catalog::check_version(&inner.registry, &item)?;
        let ticket = storage::ticket()?;
        let preview = json!({"ticket":ticket,"key":item.key,"name":item.name,"version":item.version,
             "origins":item.origins,"update":update});
        if inner.pending.len() >= 4 {
            inner.pending.clear();
        }
        inner.pending.insert(ticket, item);
        Ok(preview)
    }

    fn install(
        &self,
        mut item: Item,
        token: Arc<SourceCancellation>,
        language: &str,
    ) -> Result<Value> {
        item.session_id = storage::ticket()?;
        let session = self.mount(&item, token.clone(), language);
        let mut inner = self.finish(&item.key, &token)?;
        let (vm, _) = session?;
        catalog::metadata(&mut item, &vm.metadata())?;
        let mut registry = inner.registry.clone();
        catalog::check_version(&registry, &item)?;
        if !registry.selected.is_empty() {
            inner.cancel_requests(&registry.selected, false)
        }
        inner.pending.retain(|_, i| i.key != item.key);
        inner.cancel("@updates");
        inner.cancel(&item.key);
        inner.media.revoke(&item.key);
        registry.selected = item.key.clone();
        if let Ok(index) = registry.lookup(&item.key, self.external) {
            registry.items[index] = item;
        } else {
            if registry.items.len() >= 128 {
                return Err("limit");
            }
            registry.items.push(item);
        }
        self.save(&mut inner, registry)
    }

    fn mount(
        &self,
        item: &Item,
        token: Arc<SourceCancellation>,
        language: &str,
    ) -> Result<(Arc<SourceSession>, Arc<Transport>)> {
        let transport = Arc::new(Transport::new(self.backend.clone(), item)?);
        let script = catalog::script(item, self.external)?;
        let vm = SourceSession::mount(
            item.key.clone(),
            script,
            Some(transport.clone()),
            item.session.data.clone(),
            language,
            token,
        )
        .map_err(|e| transport.error(e))?;
        Ok((vm, transport))
    }

    fn request(
        &self,
        item: &mut Item,
        req: &Value,
        token: Arc<SourceCancellation>,
    ) -> Result<Value> {
        let result = self.run(item, req, token.clone());
        let mut inner = self.finish(&item.key, &token)?;
        let mut registry = inner.registry.clone();
        let index = registry.lookup(&item.key, self.external)?;
        let current = &mut registry.items[index];
        if !current.enabled
            || current.script != item.script
            || current.session_id != item.session_id
        {
            return Err("stale");
        }
        let action = match (&result, text(req, "op")) {
            (Err("login_expired"), _) => "expired",
            (_, "probe" | "rank" | "settings") => "data",
            (_, op) => op,
        };
        let plan = crate::source_write(
            action.to_owned(),
            item.script_digest(),
            current.script_digest(),
            true,
            item.session.changed_media_fields(&current.session),
        )
        .ok_or("stale")?;
        if plan.clear_session || action == "setting" || current.logged() != item.logged() {
            current.session_id = storage::ticket()?;
        }
        if action == "expired" {
            inner.cancel(&item.key);
            inner.media.revoke(&item.key);
            current.session.reset();
            self.vault.seal(current)?;
            self.save(&mut inner, registry)?;
            return result;
        }
        let response = result?;
        if text(req, "op") == "settings" {
            return Ok(response);
        }
        current.session = std::mem::take(&mut item.session);
        self.vault.seal(current)?;
        let state = self.save(&mut inner, registry)?;
        if plan.rotate_media {
            inner.cancel(&item.key);
            inner.media.revoke(&item.key);
        }
        if matches!(text(req, "op"), "probe" | "rank" | "setting") {
            Ok(response)
        } else {
            Ok(state)
        }
    }
}

impl SourceShelf {
    fn run(&self, item: &mut Item, req: &Value, token: Arc<SourceCancellation>) -> Result<Value> {
        use base64::{engine::general_purpose::STANDARD, Engine};
        let op = text(req, "op");
        let login = matches!(op, "login" | "cookies" | "web");
        let logged = item.logged();
        if login {
            item.session.reset()
        }
        if item.builtin == "komga" {
            if op == "login" {
                let (user, password) = (text(req, "username"), text(req, "password"));
                if user.contains(':') {
                    return Err("invalid_arguments");
                }
                let auth = STANDARD.encode(format!("{user}:{password}"));
                item.session.data = json!({"server":item.server,"auth":format!("Basic {auth}")});
            } else if !logged {
                return Err("login_required");
            }
        }
        let (vm, transport) = self.mount(item, token.clone(), text(req, "uiLanguage"))?;
        let invoke = |name: &str, args: Value| -> Result<Value> {
            let raw = vm
                .send(name, args, token.clone())
                .map_err(|e| match transport.error(e) {
                    "login_required" if login => "login_failed",
                    "login_required" if logged => "login_expired",
                    code => code,
                })?;
            serde_json::from_str(&raw).map_err(|_| "source_error")
        };
        let result = match op {
            "settings" => {
                let mut fields = invoke("#settings", json!([]))?;
                labels::settings(&mut fields, &invoke)?;
                return Ok(fields);
            }
            "setting" => {
                let field = text(req, "field");
                let input = req["input"].as_str().ok_or("invalid_arguments")?;
                if field.is_empty() || input.len() > 16384 {
                    return Err("invalid_arguments");
                }
                let mut updated = invoke("#setting", json!([field, input]))?;
                let spec = updated
                    .as_array()
                    .and_then(|v| v.iter().find(|v| text(v, "key") == field))
                    .ok_or("invalid_arguments")?;
                let value = match text(spec, "type") {
                    "callback" => None,
                    "switch" => Some(json!(input == "true")),
                    "select" | "input" => Some(json!(input)),
                    _ => return Err("invalid_arguments"),
                };
                if let Some(value) = value {
                    item.session.preferences.insert(field.into(), value);
                }
                labels::settings(&mut updated, &invoke)?;
                updated
            }
            "login" if item.login => {
                let (user, password) = (text(req, "username"), text(req, "password"));
                if user.trim().is_empty() || password.is_empty() {
                    return Err("invalid_arguments");
                }
                invoke("account.login", json!([user, password]))?
            }
            "cookies" if !item.cookies.is_empty() => {
                let values = req["values"].as_array().ok_or("invalid_arguments")?;
                if values.len() != item.cookies.len()
                    || !values
                        .iter()
                        .all(|v| v.as_str().is_some_and(|s| !s.trim().is_empty()))
                {
                    return Err("invalid_arguments");
                }
                invoke("#cookies", req["values"].clone())?
            }
            "web" if !item.website.is_empty() => {
                let storage = req["storage"].as_object().ok_or("invalid_arguments")?;
                if !storage.values().all(Value::is_string) {
                    return Err("invalid_arguments");
                }
                transport.web(&item.website, text(req, "url"), text(req, "cookies"))?;
                invoke("#web", json!([req["url"], text(req, "title"), storage]))?
            }
            "logout" => return invoke("account.logout", json!([])),
            "probe" | "rank" => {
                let meta: Value =
                    serde_json::from_str(&vm.metadata()).map_err(|_| "invalid_source")?;
                let caps = &meta["capabilities"];
                let (kind, channel) = if op == "probe" && item.search {
                    ("search", String::new())
                } else {
                    let period = |s: &String| s.split('-').next().unwrap_or_default().to_owned();
                    let mut selected = text(req, "period").to_owned();
                    if selected.is_empty() {
                        selected = period(item.ranking.first().ok_or("no_ranking")?);
                    }
                    if !item.ranking.iter().any(|s| period(s) == selected) {
                        return Err("no_ranking");
                    }
                    ("rank", selected)
                };
                let by_cursor = browse::cursor_loader(caps, kind);
                let operation =
                    crate::browse_request(kind.into(), channel.clone(), by_cursor, 1, None)
                        .ok_or("invalid_arguments")?;
                let first = if by_cursor { Value::Null } else { json!(1) };
                let reply = if kind == "search" {
                    let keyword = if item.builtin.is_empty() { "风" } else { "" };
                    invoke(&operation, json!([keyword, [], first]))?
                } else {
                    invoke(&operation, json!([channel, first]))?
                };
                let comics: Vec<_> = reply["comics"]
                    .as_array()
                    .ok_or("source_error")?
                    .iter()
                    .take(200)
                    .filter_map(|c| crate::SourceBook::parse(c, 0, None))
                    .map(|book| json!({"id":book.id,"title":book.title}))
                    .collect();
                if op == "probe" {
                    comics
                        .into_iter()
                        .next()
                        .unwrap_or_else(|| json!({"id":"","title":""}))
                } else {
                    json!({"comics":comics})
                }
            }
            _ => return Err("unsupported"),
        };
        if login && result != true {
            return Err("login_failed");
        }
        item.session.data = invoke("#snapshot", json!([]))?;
        item.session.cookies = transport.snapshot()?;
        Ok(result)
    }
}

#[cfg(test)]
mod tests;
