//! Portable data has a different schema from the local manifest. In
//! particular, never deserialize a file path, a Blob, a login or a Job.
use super::*;
use crate::shelf::{media, network};
use base64::{engine::general_purpose::STANDARD, Engine};
const MAX: usize = 16 << 20;
const FORMAT: &str = "revenera.portable";
const INVALID: &str = "invalid_arguments";

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Entry {
    folder: String,
    book: Book,
    #[serde(default)]
    updated: bool,
    #[serde(default)]
    latest: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Transfer {
    book: Book,
    chapter: Chapter,
    position: usize,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Page {
    book: Book,
    chapter: Chapter,
    page: usize, // one-based in the exchange file
    image: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Archive {
    format: String,
    version: u32,
    host: Value,
    #[serde(default)]
    folders: Vec<String>,
    #[serde(default)]
    favorites: Vec<Entry>,
    #[serde(default)]
    downloads: Vec<Transfer>,
    #[serde(default)]
    pictures: Vec<Page>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    order: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    insert: Option<String>,
}

fn id(s: &str) -> bool {
    !s.trim().is_empty()
        && s.len() <= 1024
        && !matches!(s, "." | "..")
        && !s.contains(['/', '\\', ':'])
        && !s.chars().any(char::is_control)
}
fn digest(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
fn only(v: &Value, names: &[&str]) -> Result<()> {
    let object = v.as_object().ok_or(INVALID)?;
    if object.keys().any(|k| !names.contains(&k.as_str())) {
        return Err(INVALID);
    }
    Ok(())
}
fn optional(v: &Value, field: &str, allowed: &[&str]) -> Result<()> {
    if !v[field].is_null() && !v[field].as_str().is_some_and(|s| allowed.contains(&s)) {
        return Err(INVALID);
    }
    Ok(())
}
const MODES: &[&str] = &[
    "",
    "ltr",
    "rtl",
    "vertical",
    "spread",
    "spread-rtl",
    "paged-vertical",
    "scroll-ltr",
    "scroll-rtl",
];
// Android keeps 1-based group and chapter ordinals in Room. Optional
// metadata allows an Android restore before the source is installed.
fn android_metadata(row: &Value) -> Result<()> {
    let a = &row["android"];
    only(a, &["key", "id", "title", "eid", "ep", "group", "read"])?;
    for field in ["key", "id", "title", "eid", "read"] {
        let s = a[field].as_str().ok_or(INVALID)?;
        if s.len() > if field == "read" { 262144 } else { 8192 } || s.contains('\0') {
            return Err(INVALID);
        }
    }
    let positive = |n: &Value| n.as_u64().is_some_and(|v| v > 0 && v <= i32::MAX as u64);
    use crate::reader::pair;
    if !positive(&a["ep"])
        || (!a["group"].is_null() && !positive(&a["group"]))
        || text(a, "id").trim().is_empty()
        || matches!(text(a, "key").trim(), "" | "@local" | "local")
        || pair(text(a, "key"), text(a, "id")) != text(row, "book")
        || pair("", text(a, "eid")) != text(row, "chapter")
    {
        return Err(INVALID);
    }
    Ok(())
}
fn host(v: &Value) -> Result<()> {
    only(v, &["local", "online", "pictures", "preferences"])?;
    if !v["preferences"].is_null() {
        let p = &v["preferences"];
        only(p, &["start", "mode", "theme"])?;
        optional(
            p,
            "start",
            &[
                "",
                "home",
                "favorites",
                "explore",
                "categories",
                "follow",
                "library",
                "history",
            ],
        )?;
        optional(p, "mode", MODES)?;
        optional(p, "theme", &["", "system", "light", "dark"])?;
    }
    for name in ["local", "pictures", "online"] {
        if v[name].is_null() {
            continue;
        }
        let rows = v[name].as_array().ok_or(INVALID)?;
        let online = name == "online";
        if rows.len() > if online { 2048 } else { 10000 } {
            return Err("limit");
        }
        for row in rows {
            let page = row["page"].as_u64().ok_or(INVALID)?;
            let total = if row["total"].is_null() {
                0
            } else {
                row["total"].as_u64().ok_or(INVALID)?
            };
            if page == 0
                || page > i32::MAX as u64
                || total > i32::MAX as u64
                || (total != 0 && page > total)
            {
                return Err(INVALID);
            }
            if online {
                only(row, &["book", "chapter", "page", "total", "android"])?;
                if !row["android"].is_null() {
                    android_metadata(row)?;
                }
                if !digest(text(row, "book")) || !digest(text(row, "chapter")) {
                    return Err(INVALID);
                }
            } else {
                only(
                    row,
                    &[
                        "id", "digest", "title", "page", "total", "pageKey", "group", "chapter",
                        "mode",
                    ],
                )?;
                optional(row, "mode", MODES)?;
                if !id(text(row, "id")) {
                    return Err(INVALID);
                }
                for k in ["digest", "title", "pageKey", "group", "chapter"] {
                    if row[k].is_null() {
                        continue;
                    }
                    let s = row[k].as_str().ok_or(INVALID)?;
                    if s.len() > 8192
                        || s.contains('\0')
                        || (k == "digest" && !s.is_empty() && !digest(s))
                    {
                        return Err(INVALID);
                    }
                }
            }
        }
    }
    Ok(())
}

fn exclude(req: &Value) -> Result<HashSet<&str>> {
    if req["exclude"].is_null() {
        return Ok(HashSet::new());
    }
    req["exclude"]
        .as_array()
        .ok_or(INVALID)?
        .iter()
        .map(|item| {
            item.as_str()
                .filter(|s| {
                    matches!(
                        *s,
                        "preferences" | "history" | "pictures" | "downloads" | "favorites"
                    )
                })
                .ok_or(INVALID)
        })
        .collect()
}
fn remap(mut b: Book, map: &Value) -> Result<Book> {
    if b.key == "@local" && !map.is_null() {
        if let Some(to) = map.as_object().ok_or(INVALID)?.get(&b.id) {
            b.id = to.as_str().filter(|s| id(s)).ok_or(INVALID)?.to_owned();
        }
    }
    Ok(b)
}

impl Archive {
    fn filter(&mut self, excluded: &HashSet<&str>) -> Result<()> {
        let host = self.host.as_object_mut().ok_or(INVALID)?;
        if excluded.contains("history") {
            host.remove("online");
            host.remove("local");
        }
        if excluded.contains("preferences") {
            host.remove("preferences");
            for key in ["local", "pictures"] {
                for row in host
                    .get_mut(key)
                    .and_then(Value::as_array_mut)
                    .into_iter()
                    .flatten()
                {
                    if let Some(row) = row.as_object_mut() {
                        row.remove("mode");
                    }
                }
            }
            self.order = None;
            self.insert = None;
        }
        if excluded.contains("favorites") {
            self.folders.clear();
            self.favorites.clear();
        }
        if excluded.contains("pictures") {
            host.remove("pictures");
            self.pictures.clear();
        }
        if excluded.contains("downloads") {
            self.downloads.clear();
        }
        Ok(())
    }
    fn validate(&self) -> Result<()> {
        host(&self.host)?;
        if self.folders.len() > 4096
            || self.favorites.len() > 100000
            || self.downloads.len() > 65536
            || self.pictures.len() > 10000
        {
            return Err("limit");
        }
        if !matches!(
            self.order.as_deref(),
            None | Some("keep" | "first" | "last")
        ) || !matches!(self.insert.as_deref(), None | Some("first" | "last"))
        {
            return Err(INVALID);
        }
        let mut names = HashSet::new();
        for f in &self.folders {
            if f.trim().is_empty()
                || f.trim() != f
                || f.encode_utf16().count() > 128
                || f.chars().any(char::is_control)
                || !names.insert(f)
            {
                return Err(INVALID);
            }
        }
        let check = |b: &Book| -> Result<()> {
            book(&json!({"book":b}))?;
            if b.key == "@local" && !id(&b.id) {
                return Err(INVALID);
            }
            Ok(())
        };
        let mut seen = HashSet::new();
        for f in &self.favorites {
            check(&f.book)?;
            if !names.contains(&f.folder)
                || f.latest.len() > 8192
                || !seen.insert((&f.folder, &f.book.key, &f.book.id))
            {
                return Err(INVALID);
            }
        }
        for d in &self.downloads {
            check(&d.book)?;
            if d.book.key == "@local" || d.position >= 65536 || !d.chapter.valid() {
                return Err(INVALID);
            }
        }
        for p in &self.pictures {
            check(&p.book)?;
            if p.book.key == "@local"
                || !p.chapter.valid()
                || p.page == 0
                || p.page > i32::MAX as usize
            {
                return Err(INVALID);
            }
            media::response(STANDARD.decode(&p.image).map_err(|_| INVALID)?)?;
        }
        Ok(())
    }
    fn parse(content: &str, excluded: &HashSet<&str>) -> Result<Self> {
        if content.len() > MAX {
            return Err("limit");
        }
        let raw: Value = serde_json::from_str(content).map_err(|_| INVALID)?;
        if raw["version"] != 1 || raw["format"] != FORMAT {
            return Err("unsupported");
        }
        let mut archive: Self = serde_json::from_value(raw).map_err(|_| INVALID)?;
        archive.filter(excluded)?;
        archive.validate()?;
        Ok(archive)
    }
    fn content(&self) -> Result<String> {
        let content = serde_json::to_string(self).map_err(|_| INVALID)?;
        if content.len() > MAX {
            return Err("limit");
        }
        Ok(content)
    }
    fn preview(&self, revision: u64) -> Value {
        let count = |name: &str| self.host[name].as_array().map_or(0, Vec::len);
        let local: Vec<_> = self
            .favorites
            .iter()
            .filter(|f| f.book.key == "@local")
            .map(|f| &f.book.id)
            .collect();
        json!({"host":self.host,"revision":revision,"localFavorites":local,
        "summary":{"local":count("local"),"online":count("online"),"folders":self.folders.len(),
        "favorites":self.favorites.len(),"downloads":self.downloads.len(),"pictures":self.pictures.len()+count("pictures")}})
    }
}

impl Store {
    fn archive(&self, req: &Value, excluded: &HashSet<&str>) -> Result<Archive> {
        let work = self.lock()?;
        let db = work.library();
        let mut a = Archive {
            format: FORMAT.into(),
            version: 1,
            host: req.get("host").cloned().unwrap_or_else(|| json!({})),
            order: Some(db.order.clone()),
            insert: Some(db.insert.clone()),
            folders: db.folders.clone(),
            favorites: vec![],
            downloads: vec![],
            pictures: vec![],
        };
        if !excluded.contains("favorites") {
            for f in &db.favorites {
                a.favorites.push(Entry {
                    folder: f.folder.clone(),
                    book: remap(f.book.clone(), &req["localMap"])?,
                    latest: f.latest.clone(),
                    updated: f.updated,
                });
            }
        }
        if !excluded.contains("downloads") {
            a.downloads = db
                .downloads
                .iter()
                // Android v1 transfers are source episode IDs. Neither an
                // archive option nor a host-generated chapter is an episode.
                .filter(|j| j.archive.is_none() && j.published_from.is_none())
                .map(|j| Transfer {
                    book: j.book.clone(),
                    chapter: j.chapter.clone(),
                    position: j.position,
                })
                .collect();
        }
        if !excluded.contains("pictures") {
            let mut remaining = MAX;
            for p in &db.pictures {
                remaining = remaining
                    .checked_sub(p.blob.size.div_ceil(3) * 4)
                    .ok_or("limit")?;
                a.pictures.push(Page {
                    book: p.book.clone(),
                    chapter: p.chapter.clone(),
                    page: p.page + 1,
                    image: STANDARD.encode(p.blob.read(self)?),
                });
            }
        }
        drop(work);
        a.filter(excluded)?;
        a.validate()?;
        Ok(a)
    }

    fn merge(
        &self,
        archive: Archive,
        state: &mut Library,
        map: &Value,
        added: &mut Vec<Blob>,
    ) -> Result<()> {
        let mut names: HashSet<_> = state.folders.iter().cloned().collect();
        state.folders.extend(
            archive
                .folders
                .into_iter()
                .filter(|f| names.insert(f.clone())),
        );
        let mut present: HashSet<_> = state
            .favorites
            .iter()
            .map(|f| (f.folder.clone(), f.book.key.clone(), f.book.id.clone()))
            .collect();
        for f in archive.favorites {
            let b = remap(f.book, map)?;
            if present.insert((f.folder.clone(), b.key.clone(), b.id.clone())) {
                let mut entry = Favorite::new(b, &f.folder, state.revision + 1, false);
                entry.updated = f.updated;
                entry.latest = f.latest;
                state.favorites.push(entry);
            }
        }
        let mut jobs: HashSet<_> = state
            .downloads
            .iter()
            .map(|j| (&j.book.key, &j.book.id, &j.chapter.group, &j.chapter.id))
            .map(|(k, b, g, c)| (k.clone(), b.clone(), g.clone(), c.clone()))
            .collect();
        let packages: HashSet<_> = state
            .downloads
            .iter()
            .filter(|j| j.archive.is_some())
            .map(|j| (j.book.key.clone(), j.book.id.clone()))
            .collect();
        for d in archive.downloads {
            if packages.contains(&(d.book.key.clone(), d.book.id.clone())) {
                continue;
            }
            if jobs.insert((
                d.book.key.clone(),
                d.book.id.clone(),
                d.chapter.group.clone(),
                d.chapter.id.clone(),
            )) {
                state
                    .downloads
                    .push(Job::new(d.book, d.chapter, d.position, true)?);
            }
        }
        for item in archive.pictures {
            if state.pictures.iter().any(|p| {
                p.book.matches(&item.book.key, &item.book.id)
                    && p.chapter.same(&item.chapter)
                    && p.page == item.page - 1
            }) {
                continue;
            }
            let image = STANDARD.decode(item.image).map_err(|_| INVALID)?;
            let blob = Blob::write(self, &image)?;
            added.push(blob.clone());
            state.pictures.push(Picture {
                book: item.book,
                chapter: item.chapter,
                page: item.page - 1,
                blob,
            });
        }
        if let Some(order) = archive.order {
            state.order = order;
        }
        if let Some(insert) = archive.insert {
            state.insert = insert;
        }
        Ok(())
    }
}

impl SourceShelf {
    pub(in crate::shelf) fn backup_request(&self, req: &Value) -> Result<Value> {
        let op = text(req, "op");
        let excluded = exclude(req)?;
        if op == "backupExport" {
            return Ok(json!({"content":self.personal.archive(req,&excluded)?.content()?}));
        }
        if matches!(op, "syncPull" | "syncPush") {
            let push = op == "syncPush";
            let body = if push {
                Archive::parse(text(req, "content"), &excluded)?.content()?
            } else {
                String::new()
            };
            let token = self.inner.lock().map_err(|_| "storage")?.begin("@sync");
            let reply = network::dav(self.backend.as_ref(), req, body, push, &token);
            drop(self.finish("@sync", &token)?);
            let (etag, data) = reply?;
            if push {
                return Ok(json!({"etag":etag}));
            }
            let content = Archive::parse(&data, &excluded)?.content()?;
            return Ok(json!({"etag":etag,"content":content}));
        }
        let archive = Archive::parse(text(req, "content"), &excluded)?;
        let cache = self.cache_size()?;
        let mut work = self.personal.lock()?;
        if op == "backupInspect" {
            return Ok(archive.preview(work.library().revision));
        }
        if req["revision"].as_u64() != Some(work.library().revision) {
            return Err("conflict");
        }
        // All imported pages are staged under fresh random names. A failed
        // transaction can only remove those new files, never an old copy.
        let mut state = work.library().clone();
        let mut added = Vec::new();
        let result = self
            .personal
            .merge(archive, &mut state, &req["localMap"], &mut added)
            .and_then(|_| self.personal.commit(&mut work, state));
        if let Err(error) = result {
            for blob in added {
                blob.remove(&self.personal);
            }
            return Err(error);
        }
        Ok(work.library().view(cache))
    }
}
