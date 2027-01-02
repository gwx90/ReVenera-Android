// Source-provided URLs, request headers and page IDs stay in the core.
// The client holds a short-lived reference, never a generic fetch capability.
mod canvas;

use super::{network::Transport, storage, Item, Result, SourceCancellation};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::collections::{HashMap, VecDeque};
use std::io::Cursor;

const MAX_BOOKMARKS: usize = 16_384;
const MAX_REFERENCE_BYTES: usize = 16 << 20;
pub(super) const MAX_IMAGE: usize = 16 << 20;

#[derive(Clone)]
pub(super) struct Page {
    pub chapter: String,
    pub group: Option<String>,
    pub index: usize,
}

#[derive(Clone)]
pub(super) struct Media {
    key: String,
    pub url: String,
    pub id: String,
    pub page: Option<Page>,
    cache_key: String,
}

impl Media {
    fn size(&self) -> usize {
        self.url.len()
            + self.cache_key.len()
            + self.key.len()
            + self.id.len()
            + self.page.as_ref().map_or(0, |p| {
                p.chapter.len() + p.group.as_ref().map_or(0, String::len)
            })
    }

    fn original(&self) -> String {
        if self.url.contains("@x=") {
            if let Some(sprite) = crate::media_sprite(self.url.clone()) {
                return sprite.original;
            }
        }
        self.url.clone()
    }

    // Keep the sheet in the shared cache. Cropping is per ticket and must
    // run after validating/transforming the original, outside the shelf lock.
    pub fn view(&self, shelf: &super::SourceShelf, ticket: &str, value: Value) -> Result<Value> {
        if !self.url.contains("@x=") {
            return Ok(value);
        }
        let Some(sprite) = crate::media_sprite(self.url.clone()) else {
            return Ok(value);
        };
        let bytes = STANDARD
            .decode(value["bytes"].as_str().ok_or("source_error")?)
            .map_err(|_| "source_error")?;
        let image = image::load_from_memory(&bytes).map_err(|_| "source_error")?;
        let (x, y) = (sprite.left as u32, sprite.top as u32);
        let (right, bottom) = (sprite.right as u32, sprite.bottom as u32);
        if right > image.width() || bottom > image.height() {
            return Err("source_error");
        }
        let tile = image.crop_imm(x, y, right - x, bottom - y);
        let result = png(tile)?;
        // Cropping can outlive a sign out or source replacement. No old
        // sheet may reappear after revocation while the lock was released.
        let inner = shelf.inner.lock().map_err(|_| "storage")?;
        if !inner.media.items.contains_key(ticket) {
            return Err("stale");
        }
        Ok(result)
    }

    pub fn load(
        &self,
        transport: &Transport,
        token: &SourceCancellation,
        invoke: &dyn Fn(&str, Value) -> Result<Value>,
    ) -> Result<Value> {
        let mut config = invoke(
            "#media",
            json!([
                self.original(),
                self.id,
                self.page.as_ref().map(|p| &p.chapter),
                self.page.is_none()
            ]),
        )?;
        let mut attempt = 0;
        loop {
            if token.is_cancelled() {
                return Err("cancelled");
            }
            let result = transport.image(&config, token).and_then(|mut bytes| {
                if token.is_cancelled() {
                    return Err("cancelled");
                }
                if config["transform"] == true {
                    // Leave headroom for the JSON envelope and base64 in the
                    // VM's 8 MiB message budget. Unmodified pages avoid JS.
                    if bytes.len() >= 6 << 20 {
                        return Err("limit");
                    }
                    let result = invoke("#media", json!([{"response":STANDARD.encode(bytes)}]))?;
                    bytes = STANDARD
                        .decode(result.as_str().ok_or("source_error")?)
                        .map_err(|_| "source_error")?;
                }
                let Some(script) = config["modify"].as_str().filter(|s| !s.trim().is_empty())
                else {
                    return response(bytes);
                };
                if script.len() > 1 << 20 {
                    return Err("limit");
                }
                let (_, image) = decode(&bytes)?;
                let plan = invoke("#canvas", json!([script, image.width(), image.height()]))?;
                png(canvas::draw(image, plan, token)?)
            });
            match result {
                Err(err @ ("source_error" | "timeout" | "offline"))
                    if config["retry"] == true && crate::media_retry(attempt) =>
                {
                    if token.is_cancelled() {
                        return Err("cancelled");
                    }
                    config = invoke("#media", json!([{"retry":true}]))?;
                    if config.is_null() {
                        return Err(err);
                    }
                    attempt += 1;
                }
                other => return other,
            }
        }
    }
}

#[derive(Default)]
pub(super) struct References {
    fifo: VecDeque<String>,
    items: HashMap<String, Media>,
    bytes: usize,
    // Only a live, source-bound ticket can reach an original. The internal
    // cache identity is stable across fresh tickets until explicit revocation.
    scopes: HashMap<String, (String, String)>,
    cached: VecDeque<(String, String, Value)>,
    pub cache_bytes: usize,
}

impl References {
    pub fn get(&self, key: &str, ticket: &str) -> Result<Media> {
        self.items
            .get(ticket)
            .filter(|m| m.key == key)
            .cloned()
            .ok_or("stale")
    }

    pub fn cached(&self, ticket: &str) -> Option<Value> {
        let key = &self.items.get(ticket)?.cache_key;
        self.cached
            .iter()
            .find(|(_, id, _)| id == key)
            .map(|(_, _, v)| v.clone())
    }

    pub fn cache(&mut self, ticket: &str, data: &Value) {
        let Some(bytes) = data["bytes"].as_str() else {
            return;
        };
        let Some(media) = self.items.get(ticket) else {
            return;
        };
        if self.cached.iter().any(|(_, id, _)| id == &media.cache_key) {
            return;
        }
        self.cache_bytes += bytes.len();
        self.cached
            .push_back((media.key.clone(), media.cache_key.clone(), data.clone()));
        while self.cache_bytes > 32 << 20 || self.cached.len() > 128 {
            if let Some((_, _, v)) = self.cached.pop_front() {
                self.cache_bytes -= v["bytes"].as_str().unwrap_or_default().len();
            }
        }
    }

    pub fn clear(&mut self) {
        self.cached.clear();
        self.cache_bytes = 0;
    }

    pub fn revoke(&mut self, key: &str) {
        self.scopes.remove(key);
        self.cached.retain(|(source, _, _)| source != key);
        self.cache_bytes = self
            .cached
            .iter()
            .map(|(_, _, v)| v["bytes"].as_str().unwrap_or_default().len())
            .sum();
        self.items.retain(|_, m| m.key != key);
        self.fifo.retain(|ticket| self.items.contains_key(ticket));
        self.bytes = self.items.values().map(Media::size).sum();
    }

    // Publish only after the request passes its cancellation and session checks.
    pub fn publish(&mut self, batch: Batch, item: &Item) {
        for (ticket, mut media) in batch.entries {
            // The first random ticket after mounting/sign-in is a generation
            // identifier. Do not derive it from passwords or cookie values.
            let (script, generation) = self
                .scopes
                .entry(media.key.clone())
                .or_insert_with(|| (item.script_digest(), ticket.clone()));
            media.cache_key =
                crate::media_scope_key(media.cache_key, script.clone(), generation.clone());
            self.bytes += media.size();
            self.fifo.push_back(ticket.clone());
            self.items.insert(ticket, media);
        }
        while self.bytes > MAX_REFERENCE_BYTES || self.fifo.len() > MAX_BOOKMARKS {
            let Some(old) = self.fifo.pop_front() else {
                break;
            };
            if let Some(removed) = self.items.remove(&old) {
                self.bytes -= removed.size();
            }
        }
    }
}

#[derive(Default)]
pub(super) struct Batch {
    entries: Vec<(String, Media)>,
    bytes: usize,
}

impl Batch {
    pub fn add(&mut self, key: &str, id: &str, page: Option<Page>, url: &str) -> Result<String> {
        if url.is_empty() {
            return Ok(String::new());
        }
        if self.entries.len() >= MAX_BOOKMARKS || id.len() > 8192 || url.len() > super::MAX_SCRIPT {
            return Err("limit");
        }
        let mut media = Media {
            key: key.into(),
            id: id.into(),
            page,
            url: url.into(),
            cache_key: String::new(),
        };
        media.cache_key = crate::media_cache_key(
            Some(key.into()),
            Some(id.into()),
            // The shelf represents an unchaptered page with an empty ID.
            // Android uses null and distinguishes covers by the thumbnail flag.
            media
                .page
                .as_ref()
                .map(|p| p.chapter.clone())
                .filter(|id| !id.is_empty()),
            media.page.is_none(),
            media.original(),
        );
        self.bytes += media.size();
        if self.bytes > MAX_REFERENCE_BYTES {
            return Err("limit");
        }
        let ticket = storage::ticket()?;
        self.entries.push((ticket.clone(), media));
        Ok(ticket)
    }
}

fn decode(bytes: &[u8]) -> Result<(image::ImageFormat, image::DynamicImage)> {
    if bytes.len() > MAX_IMAGE {
        return Err("limit");
    }
    let format = image::guess_format(bytes).map_err(|_| "source_error")?;
    // Some compressed inputs have tiny payloads but enormous decoded
    // surfaces. Bound pixel count even for decoders with partial limit support.
    let (w, h) = image::ImageReader::with_format(Cursor::new(bytes), format)
        .into_dimensions()
        .map_err(|_| "source_error")?;
    if w > 32_768 || h > 32_768 || u64::from(w) * u64::from(h) > 32 * 1024 * 1024 {
        return Err("limit");
    }
    let mut reader = image::ImageReader::with_format(Cursor::new(bytes), format);
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(128 << 20);
    limits.max_image_width = Some(32_768);
    limits.max_image_height = Some(32_768);
    reader.limits(limits);
    let decoded = reader.decode().map_err(|_| "source_error")?;
    Ok((format, decoded))
}

fn png(image: image::DynamicImage) -> Result<Value> {
    let mut out = Cursor::new(Vec::new());
    image
        .write_to(&mut out, image::ImageFormat::Png)
        .map_err(|_| "source_error")?;
    if out.position() > MAX_IMAGE as u64 {
        return Err("limit");
    }
    Ok(json!({"bytes":STANDARD.encode(out.into_inner())}))
}

pub(super) fn response(bytes: Vec<u8>) -> Result<Value> {
    let (format, decoded) = decode(&bytes)?;
    if matches!(format, image::ImageFormat::Png | image::ImageFormat::Jpeg) {
        drop(decoded);
        Ok(json!({"bytes":STANDARD.encode(bytes)}))
    } else {
        png(decoded)
    }
}
