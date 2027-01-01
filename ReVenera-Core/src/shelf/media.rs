// Source-provided URLs, request headers and page IDs stay in the core.
// The client holds a short-lived reference, never a generic fetch capability.
use super::{storage, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::collections::{HashMap, VecDeque};
use std::io::Cursor;

const MAX_BOOKMARKS: usize = 16_384;
const MAX_REFERENCE_BYTES: usize = 16 << 20;
pub(super) const MAX_IMAGE: usize = 16 << 20;

#[derive(Clone)]
pub(super) struct Media {
    key: String,
    pub url: String,
    pub id: String,
    pub chapter: Option<String>,
}

impl Media {
    fn size(&self) -> usize {
        self.url.len()
            + self.key.len()
            + self.id.len()
            + self.chapter.as_ref().map_or(0, String::len)
    }

    pub fn arguments(&self) -> Value {
        json!([self.url, self.id, self.chapter, self.chapter.is_none()])
    }
}

#[derive(Default)]
pub(super) struct References {
    fifo: VecDeque<String>,
    items: HashMap<String, Media>,
    bytes: usize,
    cached: VecDeque<(String, Value)>,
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
        self.cached
            .iter()
            .find(|(id, _)| id == ticket)
            .map(|(_, v)| v.clone())
    }

    pub fn cache(&mut self, ticket: &str, data: &Value) {
        let Some(bytes) = data["bytes"].as_str() else {
            return;
        };
        if !self.items.contains_key(ticket) || self.cached.iter().any(|(id, _)| id == ticket) {
            return;
        }
        self.cache_bytes += bytes.len();
        self.cached.push_back((ticket.into(), data.clone()));
        while self.cache_bytes > 32 << 20 || self.cached.len() > 128 {
            if let Some((_, v)) = self.cached.pop_front() {
                self.cache_bytes -= v["bytes"].as_str().unwrap_or_default().len();
            }
        }
    }

    pub fn clear(&mut self) {
        self.cached.clear();
        self.cache_bytes = 0;
    }

    pub fn revoke(&mut self, key: &str) {
        self.clear();
        self.items.retain(|_, m| m.key != key);
        self.fifo.retain(|ticket| self.items.contains_key(ticket));
        self.bytes = self.items.values().map(Media::size).sum();
    }

    // Publish only after the request passes its cancellation and session checks.
    pub fn publish(&mut self, batch: Batch) {
        for (ticket, media) in batch.entries {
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
    pub fn add(&mut self, key: &str, id: &str, chapter: Option<&str>, url: &str) -> Result<String> {
        if url.is_empty() {
            return Ok(String::new());
        }
        if self.entries.len() >= MAX_BOOKMARKS || id.len() > 8192 || url.len() > super::MAX_SCRIPT {
            return Err("limit");
        }
        let media = Media {
            key: key.into(),
            id: id.into(),
            chapter: chapter.map(String::from),
            url: url.into(),
        };
        self.bytes += media.size();
        if self.bytes > MAX_REFERENCE_BYTES {
            return Err("limit");
        }
        let ticket = storage::ticket()?;
        self.entries.push((ticket.clone(), media));
        Ok(ticket)
    }
}

pub(super) fn inline(url: &str) -> Result<Vec<u8>> {
    let (header, body) = url.split_once(',').ok_or("invalid_source")?;
    if !matches!(
        header,
        "data:image/png;base64"
            | "data:image/jpeg;base64"
            | "data:image/webp;base64"
            | "data:image/gif;base64"
    ) {
        return Err("unsupported");
    }
    STANDARD.decode(body).map_err(|_| "invalid_source")
}

pub(super) fn response(bytes: Vec<u8>) -> Result<Value> {
    if bytes.len() > MAX_IMAGE {
        return Err("limit");
    }
    let format = image::guess_format(&bytes).map_err(|_| "source_error")?;
    // Some compressed inputs have tiny payloads but enormous decoded
    // surfaces. Bound pixel count even for decoders with partial limit support.
    let (w, h) = image::ImageReader::with_format(Cursor::new(&bytes), format)
        .into_dimensions()
        .map_err(|_| "source_error")?;
    if w > 32_768 || h > 32_768 || u64::from(w) * u64::from(h) > 32 * 1024 * 1024 {
        return Err("limit");
    }
    let mut reader = image::ImageReader::with_format(Cursor::new(&bytes), format);
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(128 << 20);
    limits.max_image_width = Some(32_768);
    limits.max_image_height = Some(32_768);
    reader.limits(limits);
    let decoded = reader.decode().map_err(|_| "source_error")?;
    let data = if matches!(format, image::ImageFormat::Png | image::ImageFormat::Jpeg) {
        drop(decoded);
        bytes
    } else {
        let mut out = Cursor::new(Vec::new());
        decoded
            .write_to(&mut out, image::ImageFormat::Png)
            .map_err(|_| "source_error")?;
        if out.position() > MAX_IMAGE as u64 {
            return Err("limit");
        }
        out.into_inner()
    };
    Ok(json!({"bytes":STANDARD.encode(data)}))
}
