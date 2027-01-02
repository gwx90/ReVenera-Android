//! B3/F6/F7. One store per source profile. The profile holds only the
//! information the user saved, never a script, HTTP header or image URL.
//! No network request runs while the file or source registry lock is held.
mod backup;
mod exchange;
mod files;
mod transfers;

use super::{storage, text, Result, SourceShelf};
use crate::{favorite_edge, favorite_folder, favorite_insertions, RuleBookKey};
use files::Blob;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet, VecDeque};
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
    fn identity(&self) -> RuleBookKey {
        RuleBookKey {
            source_key: self.key.clone(),
            id: self.id.clone(),
        }
    }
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
        let plan =
            crate::favorites::follow_delta(&self.stamp, stamp, None, None, &self.known, &known)
                .expect("a local check has no relay revision");
        self.updated |= !baseline && plan.updated;
        self.stamp = plan.stamp;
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
        json!({"revision":self.revision,"folders":self.folders,"order":self.order,"insert":self.insert,"favorites":favorites,"pictures":pictures,"downloads":downloads,"queuedJobs":self.queued_jobs(),"cacheBytes":cache})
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
        let canonical = favorite_folder(target.into(), None).ok_or("invalid_arguments")?;
        let target = canonical.as_str();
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
                let moved = self
                    .favorites
                    .extract_if(.., |f| f.folder == name)
                    .collect();
                self.append_unique(target, moved);
            } else {
                self.folders[i] = target.into();
                for f in self.favorites.iter_mut().filter(|f| f.folder == name) {
                    f.folder = target.into();
                    f.revision = self.revision + 1;
                }
            }
        } else {
            self.folders.push(target.into());
        }
        Ok(())
    }
    fn append_unique(&mut self, target: &str, entries: Vec<Favorite>) -> usize {
        let existing = self
            .favorites
            .iter()
            .filter(|f| f.folder == target)
            .map(|f| f.book.identity())
            .collect();
        let keys = entries.iter().map(|f| f.book.identity()).collect();
        let indices = favorite_insertions(keys, existing);
        let count = indices.len();
        let mut next = indices.into_iter().peekable();
        for (i, mut f) in entries.into_iter().enumerate() {
            if next.next_if_eq(&(i as i32)).is_some() {
                f.revision = self.revision + 1;
                f.folder = target.to_owned();
                self.favorites.push(f);
            }
        }
        count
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
        if favorite_edge(self.insert.clone(), false) == Some(true) {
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
                        f.following = req["enabled"].as_bool().ok_or("invalid_arguments")?
                            && key != "@local"
                            && f.book.details;
                    }
                    if read || !f.following {
                        f.updated = false;
                    }
                    f.revision = self.revision + 1;
                }
                if read {
                    if let Some(first) = favorite_edge(self.order.clone(), false) {
                        self.favorites.sort_by_key(|f| matches(f) != first);
                    }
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
    // Reader windows share this process, and can report the same visit on every chapter change.
    visits: VecDeque<String>,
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
                    old.following
                        && old.revision == item.revision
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
                let mut visit = None;
                if op == "read" {
                    let (key, book) = (text(req, "key"), text(req, "id"));
                    if let Some(value) = req.get("visit") {
                        let token = value
                            .as_str()
                            .filter(|v| !v.is_empty() && v.len() <= 256)
                            .ok_or("invalid_arguments")?;
                        visit = Some(crate::reader::pair(&crate::reader::pair(key, book), token));
                    }
                    if visit.as_ref().is_some_and(|v| work.visits.contains(v))
                        || !work
                            .library()
                            .favorites
                            .iter()
                            .any(|f| f.book.matches(key, book))
                    {
                        drop(work);
                        return self.library_view(0);
                    }
                }
                // A disk repair may have invalidated a queued job without an
                // explicit pause. Retrying it must also drop its old cursor.
                let interrupted = if matches!(op, "pause" | "resume" | "cancelDownload") {
                    work.library()
                        .downloads
                        .iter()
                        .find(|j| j.id() == id)
                        .map(|j| {
                            let lane = work.active.get(id).map_or(id, String::as_str);
                            format!("@work:{}:{lane}", j.book.key)
                        })
                } else {
                    None
                };
                let mut state = work.library().clone();
                if op == "enqueue" && !req["archive"].is_null() {
                    let key = text(&req["book"], "key");
                    let inner = self.inner.lock().map_err(|_| "storage")?;
                    let item = &inner.registry.items[inner.registry.lookup(key, self.external)?];
                    if !item.enabled || text(req, "scriptDigest") != item.script_digest() {
                        return Err("stale");
                    }
                }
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
                if let Some(visit) = visit {
                    if work.visits.len() == 256 {
                        work.visits.pop_front();
                    }
                    work.visits.push_back(visit);
                }
                if let Some(lane) = interrupted {
                    self.inner.lock().map_err(|_| "storage")?.cancel(&lane);
                    work.active.remove(id);
                    work.plans.remove(id);
                }
            }
        }
        self.library_view(failures)
    }

    fn library_view(&self, failures: usize) -> Result<Value> {
        let cache = self.cache_size()?;
        let mut value = self.personal.lock()?.library().view(cache);
        value["failures"] = json!(failures);
        Ok(value)
    }

    fn cache_size(&self) -> Result<usize> {
        Ok(self.inner.lock().map_err(|_| "storage")?.media.cache_bytes)
    }
}
