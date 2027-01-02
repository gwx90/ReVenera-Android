//! Online navigation holds source-owned IDs and opaque, session-only image
//! references. Never use a title, list index, or bare comic ID as an identity.
use crate::{
    comic,
    pdf::Raster,
    sources::{perform, Source},
};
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
    pub fn legacy(&self) -> String {
        legacy(&self.key, &self.id)
    }
}

fn fingerprint(first: &str, second: &str) -> String {
    revenera_core::reader_identity(first.into(), second.into())
}

fn legacy(first: &str, second: &str) -> String {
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
    #[serde(default, skip_serializing)]
    pub description: String,
    pub cover: String,
    pub tags: Vec<String>,
    #[serde(default, rename = "tagLabels", skip_serializing)]
    pub tag_labels: HashMap<String, String>,
    pub details: bool,
    #[serde(
        rename = "favoriteId",
        default,
        skip_serializing_if = "String::is_empty"
    )]
    pub favorite_id: String,
}

impl Book {
    pub fn rule_key(&self) -> revenera_core::RuleBookKey {
        revenera_core::RuleBookKey {
            source_key: self.key.clone(),
            id: self.id.clone(),
        }
    }

    pub fn candidate(&self) -> revenera_core::RuleComic {
        revenera_core::RuleComic {
            key: self.rule_key(),
            title: self.title.clone(),
            subtitle: self.subtitle.clone(),
            description: self.description.clone(),
            tags: self
                .tags
                .iter()
                .chain(self.tag_labels.values())
                .cloned()
                .collect(),
        }
    }

    pub fn work(&self) -> Work {
        Work {
            key: self.key.clone(),
            id: self.id.clone(),
        }
    }
}

#[derive(Clone, Deserialize)]
pub struct DetailTag {
    pub keyword: String,
    pub namespace: String,
    pub label: String,
}

#[derive(Deserialize)]
pub struct Detail {
    #[serde(default, rename = "tagTarget")]
    pub tag_target: bool,
    #[serde(default, rename = "tagNamespaces")]
    tag_namespaces: HashMap<String, String>,
    #[serde(default, rename = "tagEntries")]
    tag_entries: Vec<DetailTag>,
    #[serde(rename = "updateTime", default)]
    pub update_time: String,
    #[serde(default)]
    pub remote: bool,
    #[serde(default)]
    pub archives: bool,
    pub book: Book,
    pub author: String,
    pub description: String,
    pub rating: String,
    pub chapters: Vec<Chapter>,
    pub related: Vec<Book>,
    pub thumbnails: Vec<String>,
    pub comments: Vec<String>,
}

pub fn display_tags(
    tags: &[String],
    labels: &HashMap<String, String>,
    detail: Option<&Detail>,
) -> Vec<DetailTag> {
    if let Some(d) = detail.filter(|d| !d.tag_entries.is_empty()) {
        return d.tag_entries.clone();
    }
    tags.iter()
        .map(|tag| DetailTag {
            keyword: tag.clone(),
            namespace: detail
                .and_then(|d| d.tag_namespaces.get(tag))
                .cloned()
                .unwrap_or_default(),
            label: labels.get(tag).unwrap_or(tag).clone(),
        })
        .collect()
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
    pub fn legacy(&self) -> String {
        legacy(&self.group, &self.id)
    }

    pub fn matches_id(&self, key: &str) -> bool {
        Self::locate(std::slice::from_ref(self), key, false).is_some()
    }

    fn catalog(chapters: &[Self]) -> Vec<revenera_core::ReaderChapter> {
        chapters
            .iter()
            .map(|ch| revenera_core::ReaderChapter {
                group: ch.group.clone(),
                id: ch.id.clone(),
                legacy: ch.legacy(),
            })
            .collect()
    }

    pub fn target(
        chapters: &[Self],
        marks: &[&Progress],
        complete: bool,
        selected: Option<i32>,
    ) -> revenera_core::ReaderTarget {
        revenera_core::reader_target(
            Self::catalog(chapters),
            marks
                .iter()
                .map(|p| revenera_core::ReaderMark {
                    key: p.chapter.clone(),
                    page: p.page as i32,
                })
                .collect(),
            complete,
            selected,
        )
    }

    pub fn locate(chapters: &[Self], key: &str, complete: bool) -> Option<usize> {
        let index =
            revenera_core::reader_positions(Self::catalog(chapters), vec![key.into()], complete);
        usize::try_from(index[0]).ok()
    }

    pub fn saved<'a>(
        chapters: &[Self],
        marks: &[&'a Progress],
        complete: bool,
    ) -> Vec<Option<&'a Progress>> {
        revenera_core::reader_chapter_marks(
            Self::catalog(chapters),
            marks.iter().map(|p| p.chapter.clone()).collect(),
            complete,
        )
        .into_iter()
        .map(|i| marks.get(i as usize).copied())
        .collect()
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

impl Scope {
    // The GTK picker stores "all" as an empty Multi. An explicit selection
    // which no longer exists must never broaden the user's search.
    pub fn targets(&self, available: Vec<String>) -> Vec<String> {
        let selected = match self {
            Scope::Local => return vec![],
            Scope::One(key) => Some(vec![key.clone()]),
            Scope::Multi(keys) => (!keys.is_empty()).then(|| keys.clone()),
        };
        revenera_core::search_sources(available, selected)
    }
}

fn read_history<'de, D: serde::Deserializer<'de>>(data: D) -> Result<Vec<String>, D::Error> {
    Ok(revenera_core::search_history(
        Vec::deserialize(data)?,
        None,
        None,
        false,
    ))
}

#[derive(Serialize, Deserialize, Clone, Default)]
pub struct Preferences {
    pub scope: Scope,
    #[serde(default, deserialize_with = "read_history")]
    pub history: Vec<String>,
    // The old JSON map remains the latest position per work. "earlier"
    // stores the remaining chapters, newest first. Old files default to an
    // empty list and need no eager rewrite.
    pub progress: BTreeMap<String, Progress>,
    #[serde(default)]
    pub recent: Vec<String>,
    #[serde(default)]
    earlier: Vec<(String, Progress)>,
    #[serde(default)]
    origins: BTreeMap<String, Origin>,
}

#[derive(Serialize, Deserialize, Clone, Default)]
pub struct Progress {
    pub chapter: String,
    pub page: u32,
    pub total: u32,
    #[serde(default)]
    pub order: i64,
}

// Local history may reopen an unfavorited work. Never retain image handles,
// chapter IDs, or URLs from a source. Portable exports carry only digests.
#[derive(Serialize, Deserialize, Clone)]
struct Origin {
    key: String,
    id: String,
    title: String,
}

impl Origin {
    fn new(work: &Work, title: &str) -> Option<Self> {
        let title = revenera_core::reader_title(work.key.clone(), work.id.clone(), title.into())?;
        Some(Self {
            key: work.key.clone(),
            id: work.id.clone(),
            title,
        })
    }

    fn book(&self) -> Book {
        Book {
            key: self.key.clone(),
            id: self.id.clone(),
            title: if self.title.is_empty() {
                self.id.clone()
            } else {
                self.title.clone()
            },
            details: true,
            ..Book::default()
        }
    }
}

impl Preferences {
    pub fn remember(&mut self, keyword: &str) {
        self.history = revenera_core::search_history(
            std::mem::take(&mut self.history),
            Some(keyword.into()),
            None,
            false,
        );
    }

    pub fn forget(&mut self, keyword: Option<&str>) {
        self.history = revenera_core::search_history(
            std::mem::take(&mut self.history),
            None,
            keyword.map(str::to_owned),
            keyword.is_none(),
        );
    }

    pub fn resume(&self, work: &Work) -> Option<&Progress> {
        self.progress
            .get(&work.identity())
            .or_else(|| self.progress.get(&work.legacy()))
    }

    pub fn marks(&self, work: &Work) -> Vec<&Progress> {
        let key = work.identity();
        let old = work.legacy();
        self.progress
            .get(&key)
            .into_iter()
            .chain(self.progress.get(&old))
            .chain(
                self.earlier
                    .iter()
                    .filter(|(id, _)| id == &key || id == &old)
                    .map(|(_, point)| point),
            )
            .collect()
    }

    pub fn book(&self, id: &str) -> Option<Book> {
        self.origins.get(id).map(Origin::book)
    }

    pub fn valid(&self) -> bool {
        fn digest(key: &str) -> bool {
            key.len() == 64 && key.bytes().all(|c| c.is_ascii_hexdigit())
        }
        let valid = |id: &String, p: &Progress| {
            digest(id)
                && digest(&p.chapter)
                && p.page < i32::MAX as u32
                && p.total <= i32::MAX as u32
                && (p.total == 0 || p.page < p.total)
        };
        self.progress.iter().all(|(id, p)| valid(id, p))
            && self
                .earlier
                .iter()
                .all(|(id, p)| self.progress.contains_key(id) && valid(id, p))
            && self.origins.iter().all(|(id, entry)| {
                let work = entry.book().work();
                self.progress.contains_key(id)
                    && work.identity() == *id
                    && Origin::new(&work, &entry.title)
                        .is_some_and(|item| item.title == entry.title)
            })
    }

    // Old files have no order field and may predate recent. Append any
    // unindexed records after the known list before asking the core to merge.
    fn ordered(
        &self,
        mut rows: Vec<(String, Progress)>,
        private: bool,
        deleted: Vec<String>,
    ) -> (Vec<(String, Progress)>, revenera_core::ReaderHistory) {
        let incoming = rows.len() as i32;
        let mut remaining = self.progress.clone();
        for id in &self.recent {
            if let Some(p) = remaining.remove(id) {
                rows.push((id.clone(), p));
            }
        }
        rows.extend(remaining);
        rows.extend(self.earlier.iter().cloned());
        let keys = rows
            .iter()
            .map(|(book, p)| revenera_core::ReaderEntry {
                book: book.clone(),
                chapter: p.chapter.clone(),
                order: p.order,
            })
            .collect();
        (
            rows,
            revenera_core::reader_history(keys, incoming, private, deleted),
        )
    }

    pub fn positions(&self) -> Vec<(String, Progress)> {
        let (rows, plan) = self.ordered(vec![], false, vec![]);
        plan.positions
            .into_iter()
            .map(|i| rows[i as usize].clone())
            .collect()
    }

    pub fn merge(
        &mut self,
        incoming: Vec<(String, Progress)>,
        private: bool,
        deleted: Vec<String>,
    ) {
        let (rows, plan) = self.ordered(incoming, private, deleted);
        self.recent.clear();
        self.progress.clear();
        for i in plan.recent {
            let (id, point) = &rows[i as usize];
            self.recent.push(id.clone());
            self.progress.insert(id.clone(), point.clone());
        }
        self.earlier = plan
            .positions
            .into_iter()
            .map(|i| &rows[i as usize])
            .filter(|(id, point)| self.progress[id].chapter != point.chapter)
            .cloned()
            .collect();
        self.origins.retain(|id, _| self.progress.contains_key(id));
    }

    pub fn record(&mut self, reading: &Reading, total: u32, order: i64, private: bool) {
        let work = &reading.work;
        let old = work.legacy();
        let key = work.identity();
        let chapter = &reading.chapters[reading.chapter];
        let rows = vec![(
            key.clone(),
            Progress {
                chapter: chapter.identity(),
                page: reading.page,
                total,
                order,
            },
        )];
        // A pre-portable digest needs the original directory to upgrade.
        // Retain missing chapters under their original digest, even if the
        // user has chosen a different chapter in the meantime.
        if let Some(first) = self.progress.get(&old).filter(|_| !private) {
            let previous: Vec<_> = std::iter::once(first)
                .chain(
                    self.earlier
                        .iter()
                        .filter(|(id, _)| id == &old)
                        .map(|(_, p)| p),
                )
                .cloned()
                .collect();
            let indices = revenera_core::reader_positions(
                Chapter::catalog(&reading.chapters),
                previous.iter().map(|p| p.chapter.clone()).collect(),
                false,
            );
            for (mut point, i) in previous.into_iter().zip(indices) {
                if let Some(ch) = reading.chapters.get(i as usize) {
                    point.chapter = ch.identity();
                }
                // Preserve the original reading time when upgrading a stored key.
                // Only the page just opened belongs in the incoming stream.
                self.earlier.push((key.clone(), point));
            }
        }
        self.merge(rows, private, if private { vec![] } else { vec![old] });
        if !private {
            if let Some(origin) = Origin::new(work, &reading.book.title) {
                self.origins.insert(key, origin);
            }
        }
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
    #[serde(default)]
    pub ranking: Vec<Choice>,
    pub categories: Vec<Choice>,
    pub filters: Vec<Filter>,
    #[serde(rename = "categoryFilters")]
    pub category_filters: Vec<Filter>,
    pub tags: Vec<String>,
    #[serde(default, rename = "tagLabels")]
    pub tag_labels: HashMap<String, String>,
    pub suggest: bool,
}

#[derive(Deserialize)]
pub struct ResultPage {
    pub comics: Vec<Book>,
    pub more: bool,
    pub cursor: String,
    #[serde(rename = "lastPage")]
    pub last_page: Option<i32>,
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

#[derive(Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TagKind {
    Search,
    Category,
}

#[derive(Deserialize)]
pub struct TagDestination {
    pub kind: TagKind,
    pub keyword: String,
    pub channel: String,
    pub options: Vec<String>,
}

#[derive(Default)]
pub struct Feed {
    pub channel: String,
    pub options: Vec<String>,
    pub language: String,
    pub page: usize,
    pub cursor: String,
    pub known_cursors: std::collections::VecDeque<String>,
    pub last_page: Option<i32>,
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
    pub fn request(&self, source: &Source, kind: Kind, term: &str) -> Value {
        if kind == Kind::Remote {
            return source.scoped(json!({"op":"remoteList","folder":self.channel,"page":self.page+1,"cursor":self.cursor}));
        }
        source.scoped(
            json!({"op":"feed","kind":kind.name(),"channel":self.channel,"keyword":term,
        "page":self.page+1,"cursor":self.cursor,"knownCursors":self.known_cursors,
        "lastPage":self.last_page,"options":self.options,"language":self.language}),
        )
    }
    pub fn accept(&mut self, key: &str, result: Result<ResultPage, String>) {
        self.accept_from(|candidate| candidate == key, result)
    }

    pub fn accept_from(
        &mut self,
        allows: impl Fn(&str) -> bool,
        result: Result<ResultPage, String>,
    ) {
        self.request_next = false;
        match result {
            Ok(response) if response.comics.iter().all(|book| allows(&book.key)) => {
                let mut seen: std::collections::HashSet<_> = self
                    .books
                    .iter()
                    .map(|b| (b.key.clone(), b.id.clone()))
                    .collect();
                self.books.extend(
                    response
                        .comics
                        .into_iter()
                        .filter(|b| seen.insert((b.key.clone(), b.id.clone())))
                        .map(Rc::new),
                );
                self.cursor = response.cursor;
                if !self.cursor.is_empty() {
                    self.known_cursors.push_back(self.cursor.clone());
                    if self.known_cursors.len() > 32 {
                        self.known_cursors.pop_front();
                    }
                }
                self.last_page = response.last_page;
                self.more = response.more;
                self.page += 1;
                self.error = None;
            }
            Ok(_) => self.error = Some("wrong_source".into()),
            Err(code) => self.error = Some(code),
        }
    }
}

// Only the raw page is cached. Every render still reruns filtering and selection.
pub struct HomeFeed {
    pub access: revenera_core::ModuleAccess,
    pub day: i32,
    pub batch: i32,
    pub keys: Vec<String>,
    pub channels: Vec<Choice>,
    pub feed: Feed,
}

// Each navigation entry owns its query, its loaded pages, and its filters.
// Source/account changes discard the affected responses, not user choices.
#[derive(Default)]
pub struct View {
    pub home: HashMap<String, HomeFeed>,
    pub collection: crate::collection::Filters,
    pub bookmark: Option<String>,
    pub scope: Option<Scope>,
    pub submitted: bool,
    pub selecting: bool,
    pub reverse: bool,
    pub chapter_batch: usize,
    sessions: HashMap<String, String>,
    pub info: HashMap<(String, String), Rc<Info>>,
    pub feeds: HashMap<(String, Kind), Feed>,
    pub detail: Option<Rc<Detail>>,
    pub preview: Option<String>,
}

impl View {
    // Returning to an old navigation entry must not reuse a cursor, remote
    // folder or sensitive row from a different session of the same script.
    pub fn observe(&mut self, source: &Source) {
        if !source.session_id.is_empty()
            && self
                .sessions
                .insert(source.key.clone(), source.session_id.clone())
                .is_some_and(|old| old != source.session_id)
        {
            self.invalidate(&source.key);
        }
    }

    pub fn invalidate(&mut self, key: &str) {
        self.home
            .retain(|_, entry| !key.is_empty() && !entry.keys.iter().any(|k| k == key));
        self.info.retain(|(k, _), _| !key.is_empty() && k != key);
        // Remote folders belong to the previous account. A new login may
        // reuse folder identifiers, so drop the selected folder as well.
        self.feeds
            .retain(|(k, kind), _| *kind != Kind::Remote || (!key.is_empty() && k != key));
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
        serde_json::from_value(json!({"comics":[{"key":key,"id":id,"title":"风","subtitle":"","tags":[],"details":true,"cover":""}],"more":true,"cursor":"二:+/风","lastPage":3})).unwrap()
    }
    #[test]
    fn selected_sources_keep_their_order_without_falling_back_to_all() {
        let available = || vec!["a".into(), "b".into(), "c".into()];
        assert_eq!(Scope::Multi(vec![]).targets(available()), available());
        assert_eq!(
            Scope::Multi(vec!["c".into(), "missing".into(), "a".into(), "c".into()])
                .targets(available()),
            ["c", "a"]
        );
        assert!(Scope::One("missing".into()).targets(available()).is_empty());
        assert!(Scope::Multi(vec!["missing".into()])
            .targets(available())
            .is_empty());
    }

    #[test]
    fn detail_tags_keep_namespaces_and_read_legacy_labels() {
        let mut data = json!({
            "book":Book { tags:vec!["海洋".into()], ..Book::default() },
            "author":"","description":"","rating":"","chapters":[],"related":[],"thumbnails":[],"comments":[],
            "tagNamespaces":{"海洋":"题材"}
        });
        let old: Detail = serde_json::from_value(data.clone()).unwrap();
        let flat = display_tags(&old.book.tags, &old.book.tag_labels, Some(&old));
        assert_eq!(flat[0].keyword, "海洋");
        assert_eq!(flat[0].namespace, "题材");
        data["tagEntries"] = json!([
            {"keyword":"海洋","namespace":"题材","label":"题材 · 海洋"},
            {"keyword":"海洋","namespace":"风格","label":"风格 · 海洋"}
        ]);
        let grouped: Detail = serde_json::from_value(data).unwrap();
        let entries = display_tags(&grouped.book.tags, &grouped.book.tag_labels, Some(&grouped));
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].keyword, entries[1].keyword);
        assert_ne!(entries[0].label, entries[1].label);
        assert_eq!(entries[1].namespace, "风格");
    }

    #[test]
    fn retry_keeps_cursor_and_never_merges_wrong_source_or_duplicate() {
        let mut feed = Feed::default();
        feed.accept("A", Ok(page("A", "007")));
        feed.accept("A", Err("offline".into()));
        feed.accept("A", Ok(page("B", "007")));
        let source = Source {
            key: "A".into(),
            script_digest: "script".into(),
            session_id: "first".into(),
            ..Source::default()
        };
        let retry = feed.request(&source, Kind::Search, "风");
        assert_eq!(retry["sessionId"], "first");
        assert_eq!(retry["scriptDigest"], "script");
        assert_eq!(retry["page"], 2);
        assert_eq!(retry["cursor"], "二:+/风");
        assert_eq!(retry["knownCursors"], json!(["二:+/风"]));
        assert_eq!(retry["lastPage"], 3);
        assert_eq!(feed.error.as_deref(), Some("wrong_source"));
        feed.accept("A", Ok(page("A", "007")));
        assert_eq!(feed.books.len(), 1);
        feed.reset();
        assert!(feed.books.is_empty() && feed.page == 0 && feed.cursor.is_empty());
        assert!(feed.known_cursors.is_empty() && feed.last_page.is_none());
    }

    #[test]
    fn changing_accounts_discards_only_the_affected_pages_and_remote_folder() {
        let mut view = View::default();
        let mut source = Source {
            key: "A".into(),
            logged: true,
            session_id: "first".into(),
            ..Source::default()
        };
        view.observe(&source);
        for key in ["A", "B"] {
            let feed = view.feeds.entry((key.into(), Kind::Search)).or_default();
            feed.accept(key, Ok(page(key, "007")));
            view.feeds
                .entry((key.into(), Kind::Remote))
                .or_default()
                .channel = "folder".into();
        }
        view.observe(&source);
        assert_eq!(view.feeds[&("A".into(), Kind::Search)].page, 1);
        source.session_id = "second".into();
        view.observe(&source);
        let reset = &view.feeds[&("A".into(), Kind::Search)];
        assert!(reset.cursor.is_empty() && reset.books.is_empty() && reset.page == 0);
        assert!(!view.feeds.contains_key(&("A".into(), Kind::Remote)));
        assert_eq!(view.feeds[&("B".into(), Kind::Search)].page, 1);
        assert_eq!(view.feeds[&("B".into(), Kind::Remote)].channel, "folder");
    }

    #[test]
    fn mixed_feed_rejects_unknown_sources_and_only_deduplicates_within_an_origin() {
        let mut feed = Feed::default();
        let allowed = |key: &str| matches!(key, "A" | "B");
        let mut first = page("A", "007");
        first.comics.extend(page("B", "007").comics);
        first.comics.extend(page("A", "007").comics);
        feed.accept_from(allowed, Ok(first));
        assert_eq!(feed.books.len(), 2);
        let mut unexpected = page("A", "008");
        unexpected.comics.extend(page("C", "009").comics);
        feed.accept_from(allowed, Ok(unexpected));
        assert_eq!(feed.error.as_deref(), Some("wrong_source"));
        assert_eq!(feed.books.len(), 2);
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
            1,
            false,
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

#[test]
fn legacy_and_portable_online_progress_resolve_without_revealing_source_ids() {
    let work = Work {
        key: "f5_a".into(),
        id: "007".into(),
    };
    let chapter = Chapter {
        group: "上卷".into(),
        id: "壹".into(),
        title: "开端".into(),
    };
    let mut state = Preferences::default();
    let old = legacy(&work.key, &work.id);
    state.progress.insert(
        old.clone(),
        Progress {
            chapter: legacy(&chapter.group, &chapter.id),
            page: 2,
            total: 5,
            order: 0,
        },
    );
    assert!(chapter.matches_id(&state.resume(&work).unwrap().chapter));
    assert_eq!(
        chapter.identity(),
        glib::compute_checksum_for_data(glib::ChecksumType::Sha256, "6:上卷壹".as_bytes())
            .unwrap()
            .to_string()
    );
    state.record(
        &Reading {
            offline: false,
            book: Arc::default(),
            work: work.clone(),
            chapters: Arc::from([chapter]),
            chapter: 0,
            page: 3,
        },
        5,
        1,
        false,
    );
    assert!(!state.progress.contains_key(&old));
    assert_eq!(state.resume(&work).unwrap().page, 3);
}

#[test]
fn rekeying_an_old_chapter_is_not_another_read_after_a_confirmed_import() {
    let work = Work {
        key: "f5_a".into(),
        id: "007".into(),
    };
    let a = Chapter {
        group: "上".into(),
        id: "e/2".into(),
        title: "A".into(),
    };
    let b = Chapter {
        group: "下".into(),
        ..a.clone()
    };
    let mut state = Preferences::default();
    state.progress.insert(
        work.legacy(),
        Progress {
            chapter: a.legacy(),
            page: 0,
            total: 5,
            order: 0,
        },
    );
    // The old and imported entries can only be associated after the first
    // real catalog arrives. Opening B must not restore the stale A.
    state.merge(
        vec![(
            work.identity(),
            Progress {
                chapter: a.identity(),
                page: 3,
                total: 5,
                order: 1,
            },
        )],
        false,
        vec![],
    );
    let reading = Reading {
        offline: false,
        book: Arc::default(),
        work: work.clone(),
        chapters: Arc::from([a, b]),
        chapter: 1,
        page: 1,
    };
    state.record(&reading, 5, 2, false);
    let marks = state.marks(&work);
    assert_eq!(marks.len(), 2);
    assert_eq!((marks[0].page, marks[1].page), (1, 3));
}

#[test]
fn android_episode_only_progress_requires_unique_id_in_complete_catalog() {
    let mut all = vec![Chapter {
        group: "上".into(),
        title: "1".into(),
        id: "e/2".into(),
    }];
    let key = fingerprint("", "e/2");
    assert_eq!(Chapter::locate(&all, &key, true), Some(0));
    assert_eq!(Chapter::locate(&all, &key, false), None);
    all.push(Chapter {
        group: "下".into(),
        title: "2".into(),
        id: "e/2".into(),
    });
    assert_eq!(Chapter::locate(&all, &key, true), None);
    assert_eq!(Chapter::locate(&all, &all[1].identity(), true), Some(1));
    all[1].group.clear();
    assert_eq!(Chapter::locate(&all, &key, true), Some(1));
}
