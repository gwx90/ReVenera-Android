//! Portable data has a different schema from the local manifest. In
//! particular, never deserialize a file path, a Blob, a login or a Job.
use crate::library::{Book, Chapter};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
type Result<T> = std::result::Result<T, &'static str>;
fn text<'a>(row: &'a Value, key: &str) -> &'a str {
    row[key].as_str().unwrap_or_default()
}
pub(crate) const MAX: usize = 16 << 20;
pub(crate) const FORMAT: &str = "revenera.portable";
pub(crate) const INVALID: &str = "invalid_arguments";

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Entry {
    pub(crate) folder: String,
    pub(crate) book: Book,
    #[serde(default)]
    pub(crate) updated: bool,
    #[serde(default)]
    pub(crate) latest: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Transfer {
    pub(crate) book: Book,
    pub(crate) chapter: Chapter,
    pub(crate) position: usize,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Page {
    pub(crate) book: Book,
    pub(crate) chapter: Chapter,
    pub(crate) page: usize, // one-based in the exchange file
    pub(crate) image: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Archive {
    pub(crate) format: String,
    pub(crate) version: u32,
    pub(crate) host: Value,
    #[serde(default)]
    pub(crate) folders: Vec<String>,
    #[serde(default)]
    pub(crate) favorites: Vec<Entry>,
    #[serde(default)]
    pub(crate) downloads: Vec<Transfer>,
    #[serde(default)]
    pub(crate) pictures: Vec<Page>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) order: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) insert: Option<String>,
    #[serde(skip)]
    pub(crate) skipped: usize,
    #[serde(skip)]
    pub(crate) file_hints: HashMap<String, String>,
}

pub(crate) fn id(s: &str) -> bool {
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
    if v.get(field).is_some() && !v[field].as_str().is_some_and(|s| allowed.contains(&s)) {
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
    only(
        a,
        &[
            "key",
            "id",
            "title",
            "eid",
            "ep",
            "group",
            "groupName",
            "read",
        ],
    )?;
    // Older Room rows know the ordinal but not the volume name. Keep the
    // ungrouped digest until the reader has seen a complete catalog.
    if let Some(name) = a.get("groupName") {
        let name = name.as_str().ok_or(INVALID)?;
        if a.get("group").is_none() || name.len() > 8192 || name.contains('\0') {
            return Err(INVALID);
        }
    }
    for field in ["key", "id", "title", "eid", "read"] {
        let s = a[field].as_str().ok_or(INVALID)?;
        if s.len() > if field == "read" { 262144 } else { 8192 } || s.contains('\0') {
            return Err(INVALID);
        }
    }
    let positive = |n: &Value| n.as_u64().is_some_and(|v| v > 0 && v <= i32::MAX as u64);
    use crate::reader::pair;
    if !positive(&a["ep"])
        || (a.get("group").is_some() && !positive(&a["group"]))
        || text(a, "id").trim().is_empty()
        || matches!(text(a, "key").trim(), "" | "@local" | "local")
        || pair(text(a, "key"), text(a, "id")) != text(row, "book")
        || pair(text(a, "groupName"), text(a, "eid")) != text(row, "chapter")
    {
        return Err(INVALID);
    }
    Ok(())
}
fn host(v: &Value) -> Result<()> {
    only(v, &["local", "online", "pictures", "preferences"])?;
    if v.get("preferences").is_some() {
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
        if v.get(name).is_none() {
            continue;
        }
        let rows = v[name].as_array().ok_or(INVALID)?;
        let online = name == "online";
        if rows.len() > if online { 2048 } else { 10000 } {
            return Err("limit");
        }
        for row in rows {
            let page = row["page"].as_u64().ok_or(INVALID)?;
            let total = if row.get("total").is_none() {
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
                if row.get("android").is_some() {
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
                    if row.get(k).is_none() {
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

pub(crate) fn exclude(req: &Value) -> Result<HashSet<&str>> {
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
    pub(crate) fn validate(&mut self) -> Result<()> {
        // Older v1 writers encoded absent optional values as JSON null.
        // Remove only known optional keys. Never hide unknown fields, null
        // rows or missing required identifiers from the strict validators.
        fn omit_nulls(value: &mut Value, fields: &[&str]) {
            if let Some(obj) = value.as_object_mut() {
                obj.retain(|k, v| !v.is_null() || !fields.contains(&k.as_str()));
            }
        }
        omit_nulls(
            &mut self.host,
            &["local", "pictures", "online", "preferences"],
        );
        if let Some(prefs) = self.host.get_mut("preferences") {
            omit_nulls(prefs, &["start", "theme", "mode"]);
        }
        for section in ["local", "pictures", "online"] {
            if let Some(rows) = self.host.get_mut(section).and_then(Value::as_array_mut) {
                for row in rows {
                    if section == "online" {
                        omit_nulls(row, &["total", "android"]);
                        if let Some(info) = row.get_mut("android") {
                            omit_nulls(info, &["group", "groupName"]);
                        }
                    } else {
                        omit_nulls(
                            row,
                            &[
                                "digest", "title", "total", "pageKey", "group", "chapter", "mode",
                            ],
                        );
                    }
                }
            }
        }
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
            b.validate()?;
            if b.key == "local" {
                return Err(INVALID);
            }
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
            if STANDARD.decode(&p.image).map_err(|_| INVALID)?.is_empty() {
                return Err(INVALID);
            }
        }
        Ok(())
    }
    pub(crate) fn parse(content: &str, excluded: &HashSet<&str>) -> Result<Self> {
        if content.len() > MAX {
            return Err("limit");
        }
        let raw: Value = serde_json::from_str(content.strip_prefix('\u{feff}').unwrap_or(content))
            .map_err(|_| INVALID)?;
        if raw["version"] != 1 || raw["format"] != FORMAT {
            return Err("unsupported");
        }
        // Shelf objects tolerate extra display fields, exchange files never do.
        for section in ["favorites", "downloads", "pictures"] {
            for row in raw[section].as_array().into_iter().flatten() {
                only(
                    &row["book"],
                    &["key", "id", "title", "subtitle", "tags", "details"],
                )?;
                if section != "favorites" {
                    only(&row["chapter"], &["group", "id", "title"])?;
                }
            }
        }
        let mut archive: Self = serde_json::from_value(raw).map_err(|_| INVALID)?;
        archive.validate()?;
        archive.select(excluded)?;
        Ok(archive)
    }
    pub(crate) fn content(&self) -> Result<String> {
        let content = serde_json::to_string(self).map_err(|_| INVALID)?;
        if content.len() > MAX {
            return Err("limit");
        }
        Ok(content)
    }
}
// Section names are part of the v1 contract. A category is absent when it
// would cause no writes. In particular, a per-book mode is a preference.
impl Archive {
    fn sections(&self) -> [(&'static str, usize); 5] {
        let count = |key: &str| self.host[key].as_array().map_or(0, Vec::len);
        let settings = self.host["preferences"]
            .as_object()
            .into_iter()
            .flat_map(|p| p.values())
            .filter(|v| v.as_str().is_some_and(|s| !s.is_empty()))
            .count()
            + usize::from(self.order.is_some())
            + usize::from(self.insert.is_some())
            + ["local", "pictures"]
                .into_iter()
                .flat_map(|key| self.host[key].as_array().into_iter().flatten())
                .filter(|r| !text(r, "mode").is_empty())
                .count();
        [
            ("history", count("local") + count("online")),
            ("favorites", self.folders.len() + self.favorites.len()),
            ("downloads", self.downloads.len()),
            ("pictures", count("pictures") + self.pictures.len()),
            ("preferences", settings),
        ]
    }
    pub(crate) fn rollback(&self) -> Vec<String> {
        self.sections()
            .into_iter()
            .filter(|(_, n)| *n > 0)
            .map(|(key, _)| key.to_owned())
            .collect()
    }

    /// Only Android stores legacy ordinals and packed read markers. Other
    /// hosts can derive a read mark from each independent position but must
    /// protect any extra history that a digest-only export would drop.
    #[cfg(feature = "shelf")]
    pub(crate) fn android_only(&self) -> usize {
        let mut books = HashMap::<&str, Vec<&Value>>::new();
        for row in self.host["online"].as_array().into_iter().flatten() {
            if let Some(info) = row.get("android") {
                books.entry(text(row, "book")).or_default().push(info);
            }
        }
        books
            .values()
            .filter(|entries| {
                let mut portable = HashSet::new();
                for info in *entries {
                    let id = text(info, "eid");
                    let group = info["group"].as_i64().map(|n| n as i32);
                    let ep = info["ep"].as_i64().unwrap_or(1);
                    if (id.is_empty() && ep != 1)
                        || (group.is_some() && text(info, "groupName").is_empty())
                    {
                        return true;
                    }
                    portable.insert(group.map_or_else(|| ep.to_string(), |g| format!("{g}-{ep}")));
                    let volume = info["groupName"].as_str().map(str::to_owned);
                    for mark in [
                        crate::reader_mark_id(Some(id.into()), None, None),
                        crate::reader_mark_id(Some(id.into()), group, None),
                        crate::reader_mark_id(Some(id.into()), None, volume),
                    ]
                    .into_iter()
                    .flatten()
                    {
                        portable.insert(mark);
                    }
                }
                entries.iter().any(|info| {
                    text(info, "read")
                        .split(',')
                        .map(str::trim)
                        .any(|key| !key.is_empty() && !portable.contains(key))
                })
            })
            .count()
    }

    #[cfg(feature = "shelf")]
    pub(crate) fn omits_data(&self) -> bool {
        self.skipped != 0 || self.android_only() > 0
    }

    pub(crate) fn select(&mut self, excluded: &HashSet<&str>) -> Result<()> {
        // Apply the same scope to preview, commit and export. If the caller
        // skips history, its digest can still disambiguate a local favorite.
        // Only the in-memory preview sees these hints, never the export.
        let mut hints = HashMap::new();
        for key in ["local", "pictures"] {
            for row in self.host[key].as_array().into_iter().flatten() {
                let name = text(row, "id");
                let hash = text(row, "digest");
                if !hash.is_empty()
                    && hints
                        .insert(name.to_owned(), hash.to_owned())
                        .is_some_and(|old| old != hash)
                {
                    return Err(INVALID);
                }
            }
        }
        let before = self.sections();
        self.filter(excluded)?;
        self.skipped += before
            .iter()
            .zip(self.sections())
            .map(|((_, n), (_, after))| n - after)
            .sum::<usize>();
        let mut needed: HashSet<&str> = self
            .favorites
            .iter()
            .filter(|f| f.book.key == "@local")
            .map(|f| f.book.id.as_str())
            .collect();
        for key in ["local", "pictures"] {
            for row in self.host[key].as_array().into_iter().flatten() {
                needed.insert(text(row, "id"));
            }
        }
        hints.retain(|name, _| needed.contains(name.as_str()));
        self.file_hints = hints;
        self.deduplicate();
        Ok(())
    }

    fn deduplicate(&mut self) {
        // The first row for each volume-qualified chapter is its latest page.
        for key in ["online", "local", "pictures"] {
            if let Some(rows) = self.host.get_mut(key).and_then(Value::as_array_mut) {
                let mut seen = HashSet::new();
                let before = rows.len();
                rows.retain(|row| {
                    let name = if key == "online" { "book" } else { "id" };
                    let position = match key {
                        "online" => text(row, "chapter").to_owned(),
                        "pictures" if text(row, "pageKey").is_empty() => row["page"].to_string(),
                        "pictures" => format!("path:{}", text(row, "pageKey")),
                        _ => String::new(),
                    };
                    seen.insert((text(row, name).to_owned(), position))
                });
                self.skipped += before - rows.len();
            }
        }
        let mut chapters = HashSet::new();
        let mut images = HashSet::new();
        let before = self.downloads.len() + self.pictures.len();
        let key =
            |b: &Book, c: &Chapter| (b.key.clone(), b.id.clone(), c.group.clone(), c.id.clone());
        self.downloads
            .retain(|d| chapters.insert(key(&d.book, &d.chapter)));
        self.pictures
            .retain(|p| images.insert((key(&p.book, &p.chapter), p.page)));
        self.skipped += before - self.downloads.len() - self.pictures.len();
    }
}

// Preserve the integer protocol for hosts. Revision is an opaque comparison
// value, not an authorization token. The same reviewed bytes must also work
// after a process restart if the prior write failed before committing.
#[cfg(feature = "shelf")]
pub(crate) fn review_revision(revision: u64, content: &str, excluded: &HashSet<&str>) -> u64 {
    use sha2::{Digest, Sha256};
    let mut hash = Sha256::new();
    hash.update(revision.to_le_bytes());
    let mut fields = excluded.iter().copied().collect::<Vec<_>>();
    fields.sort_unstable();
    for key in fields {
        hash.update(key);
        hash.update([0]);
    }
    hash.update([0]);
    hash.update(content);
    let bytes = hash.finalize();
    u64::from_le_bytes(bytes[..8].try_into().unwrap()) & (i64::MAX as u64)
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Error))]
pub enum BackupError {
    #[error("invalid_arguments")]
    Invalid,
    #[error("unsupported")]
    Unsupported,
    #[error("limit")]
    Limit,
}

impl From<&'static str> for BackupError {
    fn from(code: &'static str) -> Self {
        match code {
            "limit" => Self::Limit,
            "unsupported" => Self::Unsupported,
            _ => Self::Invalid,
        }
    }
}

/// Selected, validated rows and the sections for which a host needs an
/// undo record. This is also used by the lean Android bridge without a VM.
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug)]
pub struct BackupPlan {
    pub content: String,
    pub file_hints: HashMap<String, String>,
    pub local: i32,
    pub online: i32,
    pub favorites: i32,
    pub downloads: i32,
    pub skipped: i32,
    pub unsupported_pictures: i32,
    pub rollback: Vec<String>,
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn backup_plan(
    content: String,
    exclude: Vec<String>,
    android: bool,
) -> std::result::Result<BackupPlan, BackupError> {
    let options = serde_json::json!({"exclude":exclude});
    let excluded = self::exclude(&options)?;
    let mut archive = Archive::parse(&content, &excluded)?;
    let mut unsupported_pictures = 0;
    if android {
        // Android stores online references, not portable image payloads. Keep
        // local page bookmarks and never grant a replacement for omitted data.
        unsupported_pictures = archive.pictures.len();
        archive.skipped += unsupported_pictures;
        archive.pictures.clear();
    }
    let count = |key: &str| archive.host[key].as_array().map_or(0, Vec::len) as i32;
    Ok(BackupPlan {
        local: count("local"),
        online: count("online"),
        favorites: archive.favorites.len() as i32,
        downloads: archive.downloads.len() as i32,
        skipped: archive.skipped as i32,
        unsupported_pictures: unsupported_pictures as i32,
        rollback: archive.rollback(),
        content: archive.content()?,
        file_hints: archive.file_hints,
    })
}
