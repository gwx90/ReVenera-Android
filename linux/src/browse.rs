//! Online navigation holds source-owned IDs and opaque, session-only image
//! references. Never use a title, list index, or bare comic ID as an identity.
use crate::{comic, pdf::Raster, sources::perform};
use gtk::glib;
use revenera_core::SourceShelf;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    collections::{BTreeMap, HashMap},
    rc::Rc,
    sync::Arc,
};

#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct Work {
    pub key: String,
    pub id: String,
}

impl Work {
    pub fn identity(&self) -> String {
        fingerprint(&self.key, &self.id)
    }
}

fn fingerprint(first: &str, second: &str) -> String {
    // Some sources use URLs as IDs. No URL or query token goes into Library.json.
    let bytes = serde_json::to_vec(&(first, second)).unwrap();
    glib::compute_checksum_for_data(glib::ChecksumType::Sha256, &bytes)
        .unwrap()
        .into()
}

#[derive(Deserialize, Serialize, Clone, Default, Debug, PartialEq)]
pub struct Book {
    pub key: String,
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub cover: String,
    pub tags: Vec<String>,
    pub details: bool,
    #[serde(
        rename = "favoriteId",
        default,
        skip_serializing_if = "String::is_empty"
    )]
    pub favorite_id: String,
}

impl Book {
    pub fn work(&self) -> Work {
        Work {
            key: self.key.clone(),
            id: self.id.clone(),
        }
    }
}

#[derive(Deserialize)]
pub struct Detail {
    #[serde(rename = "updateTime", default)]
    pub update_time: String,
    #[serde(default)]
    pub remote: bool,
    pub book: Book,
    pub author: String,
    pub description: String,
    pub rating: String,
    pub chapters: Vec<Chapter>,
    pub related: Vec<Book>,
    pub thumbnails: Vec<String>,
    pub comments: Vec<String>,
}

#[derive(Clone, Serialize, Deserialize, Debug, PartialEq)]
pub struct Chapter {
    pub id: String,
    pub title: String,
    pub group: String,
}
impl Chapter {
    pub fn identity(&self) -> String {
        fingerprint(&self.group, &self.id)
    }
    pub fn label(&self) -> String {
        [&self.group[..], &self.title[..]]
            .into_iter()
            .filter(|v| !v.is_empty())
            .collect::<Vec<_>>()
            .join(" · ")
    }
}
#[derive(Clone, Debug, PartialEq)]
pub struct Reading {
    pub offline: bool,
    pub work: Work,
    pub book: Arc<Book>,
    pub chapters: Arc<[Chapter]>,
    pub chapter: usize,
    pub page: u32,
}

#[derive(Serialize, Deserialize, Clone, Default, PartialEq, Eq)]
pub enum Scope {
    #[default]
    Local,
    One(String),
    Multi(Vec<String>),
}

#[derive(Serialize, Deserialize, Clone, Default)]
pub struct Preferences {
    pub scope: Scope,
    pub history: Vec<String>,
    pub progress: BTreeMap<String, Progress>,
}

#[derive(Serialize, Deserialize, Clone)]
pub struct Progress {
    pub chapter: String,
    pub page: u32,
    pub total: u32,
}

impl Preferences {
    pub fn remember(&mut self, keyword: &str) {
        let term = keyword.trim();
        if term.is_empty() || term.contains("://") || term.chars().count() > 256 {
            return;
        }
        self.history.retain(|s| s != term);
        self.history.insert(0, term.into());
        self.history.truncate(24);
    }

    pub fn record(&mut self, reading: &Reading, total: u32) {
        self.progress.insert(
            reading.work.identity(),
            Progress {
                chapter: reading.chapters[reading.chapter].identity(),
                page: reading.page,
                total,
            },
        );
    }
}

#[derive(Clone, Deserialize)]
pub struct Choice {
    pub id: String,
    pub title: String,
}
#[derive(Deserialize)]
pub struct Filter {
    pub title: String,
    pub options: Vec<Choice>,
    pub value: String,
}

#[derive(Deserialize)]
pub struct Info {
    #[serde(default)]
    pub remote: bool,
    pub search: bool,
    pub details: bool,
    pub read: bool,
    pub discover: Vec<Choice>,
    pub categories: Vec<Choice>,
    pub filters: Vec<Filter>,
    #[serde(rename = "categoryFilters")]
    pub category_filters: Vec<Filter>,
    pub tags: Vec<String>,
    pub suggest: bool,
}

#[derive(Deserialize)]
pub struct ResultPage {
    pub comics: Vec<Book>,
    pub more: bool,
    pub cursor: String,
}

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
pub enum Kind {
    Search,
    Discover,
    Category,
    Rank,
    Remote,
}
impl Kind {
    pub fn name(self) -> &'static str {
        match self {
            Self::Search => "search",
            Self::Discover => "discover",
            Self::Category => "category",
            Self::Rank => "rank",
            Self::Remote => "remote",
        }
    }
}

#[derive(Default)]
pub struct Feed {
    pub channel: String,
    pub options: Vec<String>,
    pub language: String,
    pub page: usize,
    pub cursor: String,
    pub more: bool,
    pub books: Vec<Rc<Book>>,
    pub error: Option<String>,
    pub request_next: bool,
}

impl Feed {
    pub fn reset(&mut self) {
        *self = Self {
            channel: std::mem::take(&mut self.channel),
            options: std::mem::take(&mut self.options),
            language: std::mem::take(&mut self.language),
            ..Self::default()
        };
    }
    pub fn request(&self, key: &str, kind: Kind, term: &str) -> Value {
        if kind == Kind::Remote {
            return json!({"op":"remoteList","key":key,"folder":self.channel,"page":self.page+1,"cursor":self.cursor});
        }
        json!({"op":"feed","key":key,"kind":kind.name(),"channel":self.channel,"keyword":term,
        "page":self.page+1,"cursor":self.cursor,"options":self.options,"language":self.language})
    }
    pub fn accept(&mut self, key: &str, result: Result<ResultPage, String>) {
        self.request_next = false;
        match result {
            Ok(response) if response.comics.iter().all(|book| book.key == key) => {
                let mut seen: std::collections::HashSet<_> =
                    self.books.iter().map(|b| b.id.clone()).collect();
                self.books.extend(
                    response
                        .comics
                        .into_iter()
                        .filter(|b| seen.insert(b.id.clone()))
                        .map(Rc::new),
                );
                self.cursor = response.cursor;
                self.more = response.more;
                self.page += 1;
                self.error = None;
            }
            Ok(_) => self.error = Some("wrong_source".into()),
            Err(code) => self.error = Some(code),
        }
    }
}

// Each navigation entry owns its query, its loaded pages, and its filters.
// Source/account changes discard the affected responses, not user choices.
#[derive(Default)]
pub struct View {
    pub collection: crate::collection::Filters,
    pub bookmark: Option<String>,
    pub scope: Option<Scope>,
    pub submitted: bool,
    pub selecting: bool,
    pub reverse: bool,
    pub chapter_batch: usize,
    pub info: HashMap<(String, String), Rc<Info>>,
    pub feeds: HashMap<(String, Kind), Feed>,
    pub detail: Option<Rc<Detail>>,
    pub preview: Option<String>,
}

impl View {
    pub fn invalidate(&mut self, key: &str) {
        self.info.retain(|(k, _), _| !key.is_empty() && k != key);
        for ((k, _), feed) in &mut self.feeds {
            if key.is_empty() || k == key {
                feed.reset();
            }
        }
        if self
            .detail
            .as_ref()
            .is_some_and(|d| key.is_empty() || d.book.key == key)
        {
            self.detail = None;
        }
    }
}

#[derive(Deserialize)]
pub struct Pages {
    pub images: Vec<String>,
}

pub fn image_bytes(shelf: &SourceShelf, key: &str, url: &str) -> Result<Vec<u8>, String> {
    #[derive(Deserialize)]
    struct Image {
        bytes: String,
    }
    let image: Image = perform(shelf, json!({"op":"image","key":key,"url":url}))?;
    let bytes = glib::base64_decode(&image.bytes);
    if !bytes.starts_with(b"\x89PNG\r\n\x1a\n") && !bytes.starts_with(&[0xff, 0xd8, 0xff]) {
        return Err("image".into());
    }
    Ok(bytes)
}

pub fn raster(
    shelf: &SourceShelf,
    key: &str,
    url: &str,
    width: i32,
    page: u32,
    total: u32,
) -> Result<Raster, String> {
    let bytes = image_bytes(shelf, key, url)?;
    comic::decode(&bytes, width, page, total).map_err(|_| "image".into())
}

#[cfg(test)]
mod tests {
    use super::*;
    fn page(key: &str, id: &str) -> ResultPage {
        serde_json::from_value(json!({"comics":[{"key":key,"id":id,"title":"风","subtitle":"","tags":[],"details":true,"cover":""}],"more":true,"cursor":"二:+/风"})).unwrap()
    }
    #[test]
    fn retry_keeps_cursor_and_never_merges_wrong_source_or_duplicate() {
        let mut feed = Feed::default();
        feed.accept("A", Ok(page("A", "007")));
        feed.accept("A", Err("offline".into()));
        feed.accept("A", Ok(page("B", "007")));
        let retry = feed.request("A", Kind::Search, "风");
        assert_eq!(retry["page"], 2);
        assert_eq!(retry["cursor"], "二:+/风");
        assert_eq!(feed.error.as_deref(), Some("wrong_source"));
        feed.accept("A", Ok(page("A", "007")));
        assert_eq!(feed.books.len(), 1);
        feed.reset();
        assert!(feed.books.is_empty() && feed.page == 0 && feed.cursor.is_empty());
    }

    #[test]
    fn progress_is_scoped_and_does_not_store_image_or_chapter_urls() {
        let mut state = Preferences::default();
        let work = Work {
            key: "A".into(),
            id: "https://example.invalid/007".into(),
        };
        let chapter = Chapter {
            id: "e/2".into(),
            group: "上".into(),
            title: "风眼".into(),
        };
        let other = Chapter {
            group: "下".into(),
            ..chapter.clone()
        };
        state.record(
            &Reading {
                offline: false,
                work: work.clone(),
                book: Arc::default(),
                chapters: Arc::from([chapter]),
                chapter: 0,
                page: 1,
            },
            2,
        );
        assert_ne!(state.progress[&work.identity()].chapter, other.identity());
        assert!(!state.progress.contains_key(
            &Work {
                key: "B".into(),
                ..work
            }
            .identity()
        ));
        state.remember("风");
        state.remember("雨");
        state.remember(" 风 ");
        state.remember("https://example.invalid/secret");
        assert_eq!(state.history, ["风", "雨"]);
        assert!(!serde_json::to_string(&state).unwrap().contains("https://"));
    }
}
