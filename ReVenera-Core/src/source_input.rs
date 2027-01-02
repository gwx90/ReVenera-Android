//! User inputs cross multiple script and persistence boundaries. Decide what
//! may be stored, dispatched or displayed before handing values to the host.
use crate::rules::{blank, folded, space};
use crate::RuleComic;
use std::collections::HashSet;

const HISTORY_LIMIT: usize = 50;

/// Entries are newest first. The same normalization applies on load, after
/// a restore and on edit. Native clients own persistence and private mode.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn search_history(
    entries: Vec<String>,
    add: Option<String>,
    remove: Option<String>,
    clear: bool,
) -> Vec<String> {
    if clear {
        return vec![];
    }
    let removed = remove.as_deref().map(|s| s.trim_matches(space));
    let mut seen = HashSet::new();
    add.iter()
        .chain(entries.iter())
        .map(|s| s.trim_matches(space))
        .filter(|s| {
            !s.is_empty()
                && Some(*s) != removed
                && s.chars().take(257).count() <= 256
                && !s.chars().any(char::is_control)
                && !is_link(s)
                && seen.insert(*s)
        })
        .take(HISTORY_LIMIT)
        .map(str::to_owned)
        .collect()
}

pub(crate) fn is_link(value: &str) -> bool {
    let text = value.trim_matches(space);
    text.contains("://")
        || text.starts_with("//")
        || ["https:", "http:"].iter().any(|p| {
            text.get(..p.len())
                .is_some_and(|s| s.eq_ignore_ascii_case(p))
        })
}

/// Also recognize malformed and non-HTTP URLs as private input. They must
/// never fall through to a source's keyword suggestion or aggregate search.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_is_link(text: String) -> bool {
    is_link(&text)
}

/// Only the matching source may invoke its link callback. Pattern failures
/// affect that source alone. Number strings retain their leading zeroes.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_match(text: String, domains: Vec<String>, pattern: Option<String>) -> String {
    let input = text.trim_matches(space);
    if input.is_empty() || input.len() > 8192 {
        return String::new();
    }
    if is_link(input) {
        let valid = !input.contains('\\')
            && !input.chars().any(|c| c.is_control() || space(c))
            && input.split_once("://").is_some_and(|(scheme, rest)| {
                (scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http"))
                    && !rest.starts_with('/')
                    && !rest
                        .split(['/', '?', '#'])
                        .next()
                        .unwrap_or_default()
                        .contains('@')
            })
            && url::Url::parse(input).ok().is_some_and(|url| {
                url.host_str()
                    .is_some_and(|h| domains.iter().any(|d| h.eq_ignore_ascii_case(d)))
            });
        return if valid { "link".into() } else { String::new() };
    }
    if pattern.is_some_and(|p| !blank(&p) && source_setting_valid(p, input.into()) == Some(true)) {
        "id".into()
    } else {
        String::new()
    }
}

/// None distinguishes an invalid source validator from an invalid input.
/// Source-supplied expressions run in the bounded, non-backtracking engine.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_setting_valid(pattern: String, value: String) -> Option<bool> {
    if pattern.len() > 16_384 {
        return None;
    }
    regex_lite::RegexBuilder::new(&pattern)
        .size_limit(1 << 20)
        .build()
        .ok()
        .map(|re| re.is_match(&value))
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq)]
pub struct SourceLanguage {
    pub locale: String,
    pub keys: Vec<String>,
    pub chinese: bool,
    pub traditional: bool,
    pub tag: String,
}

/// The app's display language is independent of a source's search filters.
/// Android scripts use underscore locale keys with a language-only fallback.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_language(configured: String, system: String) -> SourceLanguage {
    let configured = configured.trim();
    let input = if configured.is_empty() || configured.eq_ignore_ascii_case("system") {
        system.trim()
    } else {
        configured
    };
    let normalized = input
        .split(['.', '@'])
        .next()
        .unwrap_or_default()
        .replace('_', "-")
        .to_ascii_lowercase();
    let tag = if normalized.len() <= 64
        && normalized
            .split('-')
            .all(|p| !p.is_empty() && p.len() <= 8 && p.bytes().all(|c| c.is_ascii_alphanumeric()))
        && normalized.split('-').next().is_some_and(|s| {
            (2..=8).contains(&s.len()) && s.bytes().all(|c| c.is_ascii_alphabetic())
        }) {
        normalized
    } else {
        "zh-cn".into()
    };
    let mut parts = tag.split('-');
    let code = parts.next().unwrap();
    let mut script = "";
    let mut region = "";
    for part in parts {
        match part.len() {
            1 => break,
            4 if script.is_empty() => script = part,
            2 if region.is_empty() => region = part,
            3 if region.is_empty() && part.bytes().all(|c| c.is_ascii_digit()) => region = part,
            _ => {}
        }
    }
    let chinese = code == "zh";
    let traditional =
        chinese && (script == "hant" || (script != "hans" && matches!(region, "tw" | "hk" | "mo")));
    let locale = if chinese {
        if traditional {
            "zh_TW".into()
        } else {
            "zh_CN".into()
        }
    } else if region.is_empty() {
        code.into()
    } else {
        format!("{code}_{}", region.to_ascii_uppercase())
    };
    let mut keys = vec![locale.clone()];
    if code != locale {
        keys.push(code.into());
    }
    SourceLanguage {
        locale,
        keys,
        chinese,
        traditional,
        tag,
    }
}

pub(crate) fn language_filter_source(key: &str) -> bool {
    matches!(key, "nhentai" | "ehentai")
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_language_filter(key: String, keyword: String) -> bool {
    language_filter_source(&key) && !keyword.contains("language:")
}

pub(crate) struct Blocked(Vec<String>);

impl Blocked {
    pub(crate) fn new(words: &[String]) -> Self {
        Self(
            words
                .iter()
                .map(|s| s.trim_matches(space))
                .filter(|s| !s.is_empty())
                .map(folded)
                .collect(),
        )
    }

    fn matches(&self, value: &str) -> bool {
        if self.0.is_empty() || value.is_empty() {
            return false;
        }
        let key = folded(value);
        self.0.iter().any(|w| key.contains(w))
    }

    pub(crate) fn hides(&self, row: &RuleComic) -> bool {
        [&row.title, &row.subtitle, &row.description]
            .into_iter()
            .chain(&row.tags)
            .any(|field| self.matches(field))
    }
}

/// Filter only after computing the continuation of the unfiltered page.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_visible(books: Vec<RuleComic>, blocked: Vec<String>) -> Vec<i32> {
    let rules = Blocked::new(&blocked);
    books
        .iter()
        .enumerate()
        .filter(|(_, b)| !rules.hides(b))
        .map(|(i, _)| i as i32)
        .collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_blocked(text: String, blocked: Vec<String>) -> bool {
    Blocked::new(&blocked).matches(&text)
}
