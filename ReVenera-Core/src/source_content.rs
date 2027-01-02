//! Script values are bounded JSON, never VM handles. Keep the row index so
//! an invalid result cannot shift a cover or source action to another book.
use serde_json::Value;
use std::collections::HashSet;

#[derive(Debug, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct SourceBook {
    pub index: i32,
    pub id: String,
    pub title: String,
    pub subtitle: Option<String>,
    pub description: String,
    pub tags: Vec<String>,
    pub max_page: Option<i32>,
    pub language: Option<String>,
    pub favorite_id: Option<String>,
    pub stars: Option<f64>,
}

fn scalar(value: &Value) -> Option<String> {
    match value {
        Value::String(s) if !s.is_empty() => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        _ => None,
    }
}

pub(crate) fn flat_tags(value: &Value) -> Vec<String> {
    let mut seen = HashSet::new();
    let groups = value
        .as_object()
        .into_iter()
        .flatten()
        .map(|(_, tags)| tags);
    std::iter::once(value)
        .chain(groups)
        .filter_map(Value::as_array)
        .flatten()
        .filter_map(scalar)
        .filter(|tag| tag.len() <= 1024 && !crate::rules::blank(tag) && seen.insert(tag.clone()))
        .take(256)
        .collect()
}

impl SourceBook {
    pub(crate) fn parse(row: &Value, index: usize, requested_id: Option<&str>) -> Option<Self> {
        let id = requested_id
            .map(str::to_owned)
            .or_else(|| scalar(&row["id"]))?;
        if crate::rules::blank(&id) || !row.is_object() {
            return None;
        }
        Some(Self {
            index: index.try_into().ok()?,
            title: scalar(&row["title"]).unwrap_or_else(|| id.clone()),
            subtitle: scalar(&row["subtitle"]).or_else(|| scalar(&row["subTitle"])),
            description: scalar(&row["description"]).unwrap_or_default(),
            tags: flat_tags(&row["tags"]),
            max_page: row["maxPage"]
                .as_f64()
                .filter(|n| (0.0..=i32::MAX as f64).contains(n))
                .map(|n| n as i32),
            favorite_id: scalar(&row["favoriteId"]),
            language: scalar(&row["language"]),
            stars: row["stars"].as_f64(),
            id,
        })
    }
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_book(raw_json: String) -> Option<SourceBook> {
    let raw: Value = serde_json::from_str(&raw_json).ok()?;
    SourceBook::parse(&raw, 0, None)
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_books(raw_json: String) -> Vec<SourceBook> {
    let Ok(rows) = serde_json::from_str::<Vec<Value>>(&raw_json) else {
        return vec![];
    };
    rows.iter()
        .enumerate()
        .filter_map(|(i, row)| SourceBook::parse(row, i, None))
        .collect()
}

const CALLABLE: &[(&str, &str)] = &[
    ("search.load", "search"),
    ("search.loadNext", "searchNext"),
    ("search.suggest", "suggest"),
    ("categoryComics.load", "category"),
    ("comic.onClickTag", "tagTarget"),
    ("categoryComics.ranking.load", "ranking"),
    ("categoryComics.ranking.loadWithNext", "rankingNext"),
    ("comic.loadInfo", "info"),
    ("comic.loadThumbnails", "thumbnails"),
    ("comic.loadComments", "comments"),
    ("comic.loadEp", "pages"),
    ("comic.link.linkToId", "link"),
    ("account.login", "login"),
    ("account.loginWithCookies.validate", "cookies"),
    ("account.loginWithWebview.onLoginSuccess", "web"),
];

/// Presence of an object is not proof it implements the operation.
/// In particular, neither half of an archive API can stand alone.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_capabilities(methods: Vec<String>, multi_folder: bool) -> Vec<String> {
    let methods: HashSet<_> = methods.iter().map(String::as_str).collect();
    let mut keys: Vec<_> = CALLABLE
        .iter()
        .filter(|(path, _)| methods.contains(path))
        .map(|(_, key)| (*key).to_owned())
        .collect();
    if methods.contains("comic.archive.getArchives")
        && methods.contains("comic.archive.getDownloadUrl")
    {
        keys.push("archives".into());
    }
    if (methods.contains("favorites.loadComics") || methods.contains("favorites.loadNext"))
        && (!multi_folder || methods.contains("favorites.loadFolders"))
    {
        keys.push("remote".into());
    }
    keys
}

/// Only stable codes cross the host boundary. Never echo raw exception text
/// (which can contain account information) in a fallback error.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_error_code(message: String) -> String {
    let message = message.to_ascii_lowercase();
    if message.contains("login expired") {
        "login_expired"
    } else if message.contains("login required") {
        "login_required"
    } else if message.contains("unsupported source operation") {
        "unsupported"
    } else {
        "source_error"
    }
    .to_owned()
}

/// Flat suggestions and grouped source tags share the same count and size
/// limits. A duplicate keyword retains its first position.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_tags(raw_json: String) -> Vec<String> {
    serde_json::from_str::<Value>(&raw_json).map_or_else(|_| vec![], |value| flat_tags(&value))
}
