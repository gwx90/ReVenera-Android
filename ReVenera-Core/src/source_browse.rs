//! Source-independent browsing rules. A native host can retain its callback
//! handles while using the same requests, pagination and tag targets as the shelf.
use crate::rules::blank;
use serde_json::Value;

const MAX_CURSOR: usize = 16384;

/// Select a fixed operation before calling the loader. A cursor is opaque, and
/// the first cursor request passes null, never page 1 or the empty string.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn browse_request(
    kind: String,
    channel: String,
    cursor_paged: bool,
    page: i32,
    cursor: Option<String>,
) -> Option<String> {
    if page < 1 || channel.len() > 8192 {
        return None;
    }
    if cursor_paged && page > 1 {
        let value = cursor.as_ref()?;
        if blank(value) || value.len() > MAX_CURSOR {
            return None;
        }
    } else if cursor.is_some() {
        return None;
    }
    let method = if cursor_paged { "loadNext" } else { "load" };
    match kind.as_str() {
        "discover" => {
            let index = channel.parse::<i32>().ok()?;
            (index >= 0 && channel == index.to_string())
                .then(|| format!("explore[{index}].{method}"))
        }
        "search" => Some(format!("search.{method}")),
        "category" if !cursor_paged && !blank(&channel) => Some("categoryComics.load".into()),
        "rank" if !blank(&channel) => Some(if cursor_paged {
            "categoryComics.ranking.loadWithNext".into()
        } else {
            "categoryComics.ranking.load".into()
        }),
        _ => None,
    }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq, Eq)]
pub struct BrowseContinuation {
    pub next: Option<String>,
    pub more: bool,
}

/// Only successful pages enter the per-query history. Failed requests can be
/// replayed with the original cursor. A script cannot change the paging mode.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn browse_page(
    cursor_paged: bool,
    page: i32,
    cursor: Option<String>,
    next: Option<String>,
    known_cursors: Vec<String>,
    max_page: Option<i32>,
    has_items: bool,
) -> BrowseContinuation {
    let valid = (1..i32::MAX).contains(&page);
    let next = next.filter(|s| {
        valid
            && cursor_paged
            && !blank(s)
            && s.len() <= MAX_CURSOR
            && cursor.as_ref() != Some(s)
            && !known_cursors.contains(s)
    });
    let more =
        valid && crate::search_has_more(cursor_paged, next.clone(), page, max_page, has_items);
    BrowseContinuation { next, more }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Default, PartialEq, Eq)]
pub struct BrowseJump {
    pub category: bool,
    pub keyword: String,
    pub param: Option<String>,
    pub options: Vec<String>,
}

fn text(value: &Value) -> Option<String> {
    match value {
        Value::String(s) => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

impl BrowseJump {
    // Hosts supporting old source versions must handle all three target shapes.
    pub(crate) fn decode(raw: &Value, fallback: &str) -> Self {
        let mut jump = Self {
            keyword: fallback.to_owned(),
            ..Self::default()
        };
        if raw.is_object() {
            let attr = &raw["attributes"];
            jump.category =
                raw["page"].as_str().or_else(|| raw["action"].as_str()) == Some("category");
            if let Some(keyword) = [
                &attr["category"],
                &attr["text"],
                &attr["keyword"],
                &raw["keyword"],
            ]
            .into_iter()
            .find_map(text)
            .filter(|s| !blank(s))
            {
                jump.keyword = keyword;
            }
            if jump.category {
                jump.param = text(&attr["param"])
                    .or_else(|| text(&raw["param"]))
                    .filter(|s| !blank(s));
            }
            if let Some(options) = attr["options"]
                .as_array()
                .or_else(|| raw["options"].as_array())
            {
                jump.options = options
                    .iter()
                    .map(|v| text(v).unwrap_or_default())
                    .collect();
            }
        } else if let Some(value) = raw.as_str() {
            if let Some(name) = value.strip_prefix("category:") {
                jump.category = true;
                if let Some((name, param)) =
                    name.split_once('@').filter(|(name, _)| !name.is_empty())
                {
                    jump.keyword = name.into();
                    jump.param = Some(param.into());
                } else {
                    jump.keyword = name.into();
                }
            } else if let Some(query) = value.strip_prefix("search:") {
                jump.keyword = query.into();
            }
        }
        jump
    }
}

/// JSON represents the untyped script result. Only the selected fields above
/// leave this function. Do not transfer callbacks or script objects as options.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn browse_jump(target_json: String, fallback: String) -> BrowseJump {
    BrowseJump::decode(
        &serde_json::from_str(&target_json).unwrap_or(Value::Null),
        &fallback,
    )
}

/// The host runs dynamic loaders. Bare strings from those loaders are searches,
/// while static legacy declarations use itemType and positional parameters.
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq, Eq)]
pub struct SourceCategoryItem {
    pub title: String,
    pub target: Option<BrowseJump>,
}

pub(crate) fn category_items(part: &Value, dynamic: bool) -> Vec<SourceCategoryItem> {
    let namespace = part["name"].as_str().unwrap_or_default();
    let kind = part["itemType"].as_str().unwrap_or("category");
    part["categories"]
        .as_array()
        .into_iter()
        .flatten()
        .take(1024)
        .enumerate()
        .filter_map(|(index, item)| {
            let title = item.as_str().or_else(|| item["label"].as_str())?.to_owned();
            if blank(&title) {
                return None;
            }
            let target = if !item["target"].is_null() {
                Some(BrowseJump::decode(&item["target"], &title))
            } else if !dynamic && item.is_string() {
                let category = kind == "category";
                let keyword = if kind == "search_with_namespace" {
                    format!("{namespace}:{title}")
                } else {
                    title.clone()
                };
                let param = if category {
                    text(&part["groupParam"])
                        .or_else(|| text(&part["categoryParams"][index]))
                        .filter(|v| !blank(v))
                } else {
                    None
                };
                Some(BrowseJump {
                    category,
                    keyword,
                    param,
                    options: vec![],
                })
            } else {
                None
            };
            Some(SourceCategoryItem { title, target })
        })
        .collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_category_items(part_json: String, dynamic: bool) -> Vec<SourceCategoryItem> {
    serde_json::from_str(&part_json).map_or_else(|_| vec![], |part| category_items(&part, dynamic))
}
