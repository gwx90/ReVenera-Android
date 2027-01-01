//! B3/F6/F7. One store per source profile. The profile holds only the
//! information the user saved, never a script, HTTP header or image URL.
//! No network request runs while the file or source registry lock is held.
mod backup;
mod exchange;
mod files;
mod transfers;

use super::{storage, text, Result, SourceShelf};
use files::Blob;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::Mutex;
use transfers::{Job, Plan};

const DEFAULT: &str = "默认收藏";

pub(super) fn handles(op: &str) -> bool {
    matches!(
        op,
        "library"
            | "importFolder"
            | "exportFolder"
            | "syncFolder"
            | "insert"
            | "transfer"
            | "markRead"
            | "folder"
            | "removeFolder"
            | "favorite"
            | "unfavorite"
            | "order"
            | "reorder"
            | "read"
            | "follow"
            | "checkUpdates"
            | "picture"
            | "removePicture"
            | "enqueue"
            | "step"
            | "pause"
            | "resume"
            | "prioritize"
            | "cancelDownload"
            | "clearCache"
            | "offlineDetail"
            | "offlinePages"
    )
}

#[derive(Clone, Serialize, Deserialize)]
struct Book {
    key: String,
    id: String,
    title: String,
    #[serde(default)]
    subtitle: String,
    #[serde(default)]
    tags: Vec<String>,
    #[serde(default = "yes")]
    details: bool,
}
fn yes() -> bool {
    true
}

fn book(req: &Value) -> Result<Book> {
    let book: Book =
        serde_json::from_value(req["book"].clone()).map_err(|_| "invalid_arguments")?;
    if [&book.key, &book.id, &book.title]
        .iter()
        .any(|s| s.trim().is_empty() || s.len() > 8192)
        || book.subtitle.len() > 8192
        || book.tags.len() > 256
        || book.tags.iter().any(|s| s.len() > 1024)
    {
        return Err("invalid_arguments");
    }
    Ok(book)
}
impl Book {
    fn matches(&self, key: &str, id: &str) -> bool {
        self.key == key && self.id == id
    }
    fn view(&self) -> Value {
        let mut b = json!(self);
        b["cover"] = json!("");
        b
    }
}
#[derive(Clone, Serialize, Deserialize)]
struct Chapter {
    id: String,
    #[serde(default)]
    group: String,
    #[serde(default)]
    title: String,
}
impl Chapter {
    fn same(&self, other: &Self) -> bool {
        self.id == other.id && self.group == other.group
    }
    fn valid(&self) -> bool {
        self.id.len() <= 8192 && self.group.len() <= 8192 && self.title.len() <= 8192
    }
}
fn chapters(v: &Value) -> Result<Vec<Chapter>> {
    let list: Vec<Chapter> = serde_json::from_value(v.clone()).map_err(|_| "invalid_arguments")?;
    if list.len() > 65536 || !list.iter().all(Chapter::valid) {
        return Err("invalid_arguments");
    }
    Ok(list)
}

#[derive(Clone, Serialize, Deserialize)]
struct Favorite {
    #[serde(default)]
    cover: Option<Blob>,
    book: Book,
    folder: String,
    following: bool,
    updated: bool,
    latest: String,
    known: Vec<String>,
    stamp: String,
    revision: u64,
}
// Match FollowChecks.kt. Some sources put the day in a localized tag
// and some use non-padded numbers, so plain string comparison is unsafe.
pub(super) fn calendar(value: &str) -> Option<(u16, u8, u8)> {
    if value.len() > 32 {
        return None;
    }
    static DAY: std::sync::LazyLock<regex_lite::Regex> = std::sync::LazyLock::new(|| {
        regex_lite::Regex::new(r"([0-9]{4})[-/.年]([0-9]{1,2})[-/.月]([0-9]{1,2})(?:$|[^0-9])")
            .expect("calendar pattern")
    });
    let parts = DAY.captures(value)?;
    let year: u16 = parts[1].parse().ok()?;
    let month: u8 = parts[2].parse().ok()?;
    let day: u8 = parts[3].parse().ok()?;
    let max = match month {
        2 if year % 400 == 0 || year % 4 == 0 && year % 100 != 0 => 29,
        2 => 28,
        4 | 6 | 9 | 11 => 30,
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        _ => return None,
    };
    (1..=max).contains(&day).then_some((year, month, day))
}

fn newer(next: &str, old: &str) -> bool {
    if let (Some(a), Some(b)) = (calendar(next), calendar(old)) {
        return a > b;
    }
    matches!((next.parse::<u64>(),old.parse::<u64>()),(Ok(a),Ok(b)) if a>b)
}

impl Favorite {
    fn new(book: Book, folder: &str, revision: u64, follow: bool) -> Self {
        Self {
            cover: None,
            folder: folder.into(),
            following: follow && book.key != "@local" && book.details,
            book,
            updated: false,
            latest: String::new(),
            known: vec![],
            stamp: String::new(),
            revision,
        }
    }
    fn observe(&mut self, chapters: &[Chapter], stamp: &str, baseline: bool) {
        let known: Vec<_> = chapters
            .iter()
            .map(|c| files::hash(json!([c.group, c.id]).to_string().as_bytes()))
            .collect();
        let old: HashSet<_> = self.known.iter().collect();
        if !baseline
            && ((!old.is_empty() && known.iter().any(|id| !old.contains(id)))
                || newer(stamp, &self.stamp))
        {
            self.updated = true;
        }
        if self.stamp.is_empty() || newer(stamp, &self.stamp) {
            self.stamp = stamp.into();
        }
        self.known = known;
        self.latest = chapters
            .last()
            .map(|c| {
                if c.group.is_empty() {
                    c.title.clone()
                } else {
                    format!("{} · {}", c.group, c.title)
                }
            })
            .unwrap_or_default();
    }
}

#[derive(Clone, Serialize, Deserialize)]
struct Picture {
    book: Book,
    chapter: Chapter,
    page: usize,
    blob: Blob,
}

#[derive(Clone, Serialize, Deserialize)]
struct Library {
    version: u8,
    revision: u64,
    folders: Vec<String>,
    order: String,
    #[serde(default = "append")]
    insert: String,
    #[serde(default)]
    links: HashMap<String, exchange::Link>,
    favorites: Vec<Favorite>,
    pictures: Vec<Picture>,
    downloads: Vec<Job>,
}
fn append() -> String {
    "last".into()
}
impl Default for Library {
    fn default() -> Self {
        Self {
            version: 1,
            revision: 0,
            folders: vec![DEFAULT.into()],
            order: "keep".into(),
            insert: append(),
            links: HashMap::new(),
            favorites: vec![],
            pictures: vec![],
            downloads: vec![],
        }
    }
}
impl Library {
    fn view(&self, cache: usize) -> Value {
        let favorites:Vec<_>=self.favorites.iter().map(|f|{
            let mut book=f.book.view();
            if let Some(blob)=&f.cover {book["cover"]=json!(blob.reference());}
            json!({"book":book,"folder":f.folder,"updated":f.updated,"following":f.following,"latest":f.latest})
        }).collect();
        let pictures:Vec<_>=self.pictures.iter().map(|p|json!({"book":p.book.view(),"chapter":p.chapter,"page":p.page,"cover":p.blob.reference()})).collect();
        let downloads: Vec<_> = self.downloads.iter().map(Job::view).collect();
        json!({"revision":self.revision,"folders":self.folders,"order":self.order,"insert":self.insert,"favorites":favorites,"pictures":pictures,"downloads":downloads,"cacheBytes":cache})
    }
    fn folder(&mut self, req: &Value) -> Result<()> {
        let name = text(req, "folder").trim();
        let remove = text(req, "op") == "removeFolder";
        let target = if remove {
            DEFAULT
        } else if req.get("name").is_some() {
            text(req, "name").trim()
        } else {
            name
        };
        if target.is_empty()
            || target.encode_utf16().count() > 128
            || target.chars().any(char::is_control)
        {
            return Err("invalid_arguments");
        }
        if !remove && self.folders.iter().any(|n| n == target) {
            return Err("duplicate");
        }
        if remove || req.get("name").is_some() {
            if name == DEFAULT {
                return Err("denied");
            }
            let i = self
                .folders
                .iter()
                .position(|n| n == name)
                .ok_or("missing_folder")?;
            if let Some(link) = self.links.remove(name) {
                if !remove {
                    self.links.insert(target.into(), link);
                }
            }
            if remove {
                self.folders.remove(i);
            } else {
                self.folders[i] = target.into();
            }
            for f in self.favorites.iter_mut().filter(|f| f.folder == name) {
                f.folder = target.into();
            }
            if remove {
                let mut seen = HashSet::new();
                self.favorites.retain(|f| {
                    seen.insert((f.folder.clone(), f.book.key.clone(), f.book.id.clone()))
                });
            }
        } else {
            self.folders.push(target.into());
        }
        Ok(())
    }
    fn favorite(&mut self, req: &Value) -> Result<()> {
        let book = book(req)?;
        let folder = text(req, "folder");
        let from = text(req, "from");
        if !self.folders.iter().any(|s| s == folder) {
            return Err("missing_folder");
        }
        let same = |f: &Favorite| f.book.matches(&book.key, &book.id);
        let existing = self
            .favorites
            .iter()
            .find(|f| same(f) && (from.is_empty() || from == f.folder))
            .cloned();
        if existing.is_none() && !from.is_empty() {
            return Err("stale");
        }
        if req["copy"] != true {
            self.favorites.retain(|f| {
                !same(f) || f.folder == folder || (!from.is_empty() && from != f.folder)
            });
        }
        if let Some(f) = self
            .favorites
            .iter_mut()
            .find(|f| same(f) && f.folder == folder)
        {
            f.book = book;
            return Ok(());
        }
        let mut f = if let Some(mut entry) = existing {
            entry.folder = folder.into();
            entry.book = book;
            entry
        } else {
            let mut new = Favorite::new(book, folder, self.revision + 1, true);
            if req["chapters"].is_array() {
                new.observe(&chapters(&req["chapters"])?, text(req, "updateTime"), true);
            }
            new
        };
        f.revision = self.revision + 1;
        if self.insert == "first" {
            self.favorites.insert(0, f)
        } else {
            self.favorites.push(f)
        }
        Ok(())
    }
    fn change(&mut self, req: &Value) -> Result<()> {
        let (key, id, folder) = (text(req, "key"), text(req, "id"), text(req, "folder"));
        let matches =
            |f: &Favorite| f.book.matches(key, id) && (folder.is_empty() || f.folder == folder);
        match text(req, "op") {
            "folder" | "removeFolder" => self.folder(req)?,
            "favorite" => self.favorite(req)?,
            "transfer" => self.transfer(req)?,
            "insert" => match text(req, "value") {
                s @ ("first" | "last") => self.insert = s.into(),
                _ => return Err("invalid_arguments"),
            },
            "markRead" => {
                if (key.is_empty() || id.is_empty()) && !req["folder"].is_string() {
                    return Err("invalid_arguments");
                }
                for f in self.favorites.iter_mut().filter(|f| {
                    (key.is_empty() || f.book.matches(key, id))
                        && (folder.is_empty() || f.folder == folder)
                }) {
                    f.updated = false;
                    f.revision = self.revision + 1;
                }
            }
            "unfavorite" => self.favorites.retain(|f| !matches(f)),
            "order" => match text(req, "order") {
                v @ ("first" | "last" | "keep") => self.order = v.into(),
                _ => return Err("invalid_arguments"),
            },
            "reorder" => {
                let index = req["index"].as_u64().ok_or("invalid_arguments")? as usize;
                let pos = self.favorites.iter().position(matches).ok_or("stale")?;
                let entry = self.favorites.remove(pos);
                let dest = self
                    .favorites
                    .iter()
                    .enumerate()
                    .filter(|(_, f)| f.folder == folder)
                    .nth(index)
                    .map_or(self.favorites.len(), |(i, _)| i);
                self.favorites.insert(dest, entry);
            }
            "read" | "follow" => {
                let read = text(req, "op") == "read";
                for f in self.favorites.iter_mut().filter(|f| matches(f)) {
                    if !read {
                        f.following =
                            req["enabled"].as_bool().ok_or("invalid_arguments")? && key != "@local";
                    }
                    if read || !f.following {
                        f.updated = false;
                    }
                    f.revision = self.revision + 1;
                }
                if read && self.order != "keep" {
                    self.favorites
                        .sort_by_key(|f| matches(f) == (self.order == "last"));
                }
            }
            "removePicture" => {
                let (chapter, page) = picture_location(req)?;
                self.pictures.retain(|p| {
                    !(p.book.matches(key, id) && p.chapter.same(&chapter) && p.page == page)
                });
            }
            "enqueue" | "cancelDownload" | "pause" | "resume" | "prioritize" => self.queue(req)?,
            _ => return Err("unsupported"),
        }
        Ok(())
    }
}
fn picture_location(req: &Value) -> Result<(Chapter, usize)> {
    let chapter: Chapter =
        serde_json::from_value(req["chapter"].clone()).map_err(|_| "invalid_arguments")?;
    let page = req["page"]
        .as_u64()
        .filter(|v| *v < 65536)
        .ok_or("invalid_arguments")?;
    if !chapter.valid() {
        return Err("invalid_arguments");
    }
    Ok((chapter, page as usize))
}

#[derive(Default)]
struct Work {
    state: Option<Library>,
    plans: HashMap<String, Plan>,
    active: HashMap<String, String>,
}
pub(super) struct Store {
    dir: PathBuf,
    work: Mutex<Work>,
}

impl SourceShelf {
    fn background(&self, req: &Value) -> Result<Value> {
        let inner = self.inner.lock().map_err(|_| "storage")?;
        let ix = inner.registry.lookup(text(req, "key"), self.external)?;
        if !inner.registry.items[ix].enabled {
            return Err("disabled");
        }
        self.browse(inner, ix, req, true)
    }

    fn check_updates(&self, folder: &str) -> Result<usize> {
        let mut entries = self.personal.lock()?.library().favorites.clone();
        entries.retain(|f| folder.is_empty() || f.folder == folder);
        let mut seen = HashSet::new();
        let mut failures = 0;
        for f in &entries {
            if !f.following || f.book.key == "@local" || !seen.insert((&f.book.key, &f.book.id)) {
                continue;
            }
            let result = self.background(
                &json!({"op":"detail","key":f.book.key,"id":f.book.id,"checkOnly":true}),
            );
            let Ok(data) = result else {
                failures += 1;
                continue;
            };
            let list = chapters(&data["chapters"])?;
            let mut work = self.personal.lock()?;
            let mut state = work.library().clone();
            let mut changed = false;
            for item in state
                .favorites
                .iter_mut()
                .filter(|item| item.following && item.book.matches(&f.book.key, &f.book.id))
            {
                // A read, remove, move or unfollow while checking wins.
                if entries.iter().any(|old| {
                    old.revision == item.revision
                        && old.folder == item.folder
                        && old.book.matches(&item.book.key, &item.book.id)
                }) {
                    item.observe(&list, text(&data, "updateTime"), false);
                    item.revision = state.revision + 1;
                    changed = true;
                }
            }
            if changed {
                self.personal.commit(&mut work, state)?;
            }
        }
        Ok(failures)
    }

    pub(super) fn personal_request(&self, req: &Value) -> Result<Value> {
        let op = text(req, "op");
        let id = text(req, "job");
        let mut failures = 0;
        match op {
            "offlineDetail" | "offlinePages" | "image" => return self.personal.offline(req),
            "library" => {}
            "clearCache" => self.inner.lock().map_err(|_| "storage")?.media.clear(),
            "checkUpdates" => failures = self.check_updates(text(req, "folder"))?,
            "importFolder" | "exportFolder" | "syncFolder" => return self.exchange_folder(req),
            "picture" => self.save_picture(req)?,
            "step" => self.step(id)?,
            _ => {
                let cover = if op == "favorite" {
                    self.saved_cover(req)
                } else {
                    None
                };
                let mut work = self.personal.lock()?;
                if op == "read"
                    && !work
                        .library()
                        .favorites
                        .iter()
                        .any(|f| f.book.matches(text(req, "key"), text(req, "id")))
                {
                    return Ok(work.library().view(self.cache_size()?));
                }
                let interrupted = if matches!(op, "pause" | "cancelDownload") {
                    work.library()
                        .downloads
                        .iter()
                        .find(|j| j.id() == id)
                        .map(|j| format!("@work:{}:{id}", j.book.key))
                } else {
                    None
                };
                let mut state = work.library().clone();
                state.change(req)?;
                let mut saved = None;
                if let Some(bytes) = cover {
                    if let Some(f) = state.favorites.iter_mut().find(|f| {
                        f.folder == text(req, "folder")
                            && f.book
                                .matches(text(&req["book"], "key"), text(&req["book"], "id"))
                            && f.cover.is_none()
                    }) {
                        saved = Blob::write(&self.personal, &bytes).ok();
                        f.cover = saved.clone();
                    }
                }
                if let Err(reason) = self.personal.commit(&mut work, state) {
                    if let Some(blob) = saved {
                        blob.remove(&self.personal);
                    }
                    return Err(reason);
                }
                if let Some(lane) = interrupted {
                    self.inner.lock().map_err(|_| "storage")?.cancel(&lane);
                    work.active.remove(id);
                    work.plans.remove(id);
                }
            }
        }
        let cache = self.cache_size()?;
        let mut value = self.personal.lock()?.library().view(cache);
        value["failures"] = json!(failures);
        Ok(value)
    }

    fn cache_size(&self) -> Result<usize> {
        Ok(self.inner.lock().map_err(|_| "storage")?.media.cache_bytes)
    }
}
