//! Pure Android-compatible content rules v1. Inputs are snapshots. Returned
//! indices are zero-based positions in the corresponding input, never book IDs.
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, Eq, Hash, PartialEq)]
#[cfg_attr(
    feature = "shelf",
    derive(serde::Deserialize, serde::Serialize),
    serde(deny_unknown_fields)
)]
pub struct RuleBookKey {
    pub source_key: String,
    pub id: String,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[cfg_attr(
    feature = "shelf",
    derive(serde::Deserialize, serde::Serialize),
    serde(deny_unknown_fields)
)]
pub struct RuleComic {
    pub key: RuleBookKey,
    pub title: String,
    pub subtitle: String,
    pub description: String,
    pub tags: Vec<String>,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct RuleChapter {
    pub id: Option<String>,
    pub ep: i32,
    pub group: Option<i32>,
}

// Match shuffled(Random(seed: Int)) on Android. Fisher-Yates uses Kotlin's
// XorWow generator and bounded draws, including its power-of-two fast path.
pub(crate) fn shuffle(order: &mut [usize], seed: i32) {
    let low = seed as u32;
    let high = (seed >> 31) as u32;
    let mut state = [low, high, 0, 0, !low];
    let mut add = (low << 10) ^ (high >> 4);
    let mut next = || {
        let t = state[0] ^ (state[0] >> 2);
        let v = state[4];
        state.rotate_left(1);
        state[4] = t ^ (t << 1) ^ v ^ (v << 4);
        add = add.wrapping_add(362437);
        state[4].wrapping_add(add)
    };
    for _ in 0..64 {
        next();
    }
    for i in (1..order.len()).rev() {
        let bound = (i + 1) as u32;
        let target = if bound.is_power_of_two() {
            next() >> (32 - bound.ilog2())
        } else {
            let limit = (1_u32 << 31) / bound * bound;
            loop {
                let sample = next() >> 1;
                if sample < limit {
                    break sample % bound;
                }
            }
        };
        order.swap(i, target as usize);
    }
}

/// One wave can add at most 24 candidates, including those already selected.
/// The first occurrence after shuffling wins, even if it is later filtered out.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_candidates(
    wave: Vec<RuleBookKey>,
    selected: Vec<RuleBookKey>,
    allowed: Vec<String>,
    seed: i32,
) -> Vec<i32> {
    let mut order: Vec<_> = (0..wave.len()).collect();
    shuffle(&mut order, seed);
    let mut seen: HashSet<_> = selected.iter().collect();
    let remaining = 24_usize.saturating_sub(seen.len());
    order
        .into_iter()
        .filter(|&i| allowed.contains(&wave[i].source_key) && seen.insert(&wave[i]))
        .take(remaining)
        .map(|i| i as i32)
        .collect()
}

// Kotlin/JVM Char.isWhitespace is Character.isWhitespace || isSpaceChar.
fn space(c: char) -> bool {
    matches!(c, '\u{1c}'..='\u{1f}') || c != '\u{85}' && c.is_whitespace()
}

pub(crate) fn blank(s: &str) -> bool {
    s.chars().all(space)
}

// Kotlin's ignoreCase uses simple case mappings, not multi-character expansions.
pub(crate) fn folded(s: &str) -> String {
    s.chars()
        .map(|c| {
            let mut upper = c.to_uppercase();
            let first = upper.next().unwrap_or(c);
            let single = if upper.next().is_none() { first } else { c };
            single.to_lowercase().next().unwrap_or(single)
        })
        .collect()
}

/// Only query local storage for these candidates. Keep the previous batch
/// behind new titles without changing the relative order within either part.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_eligible(
    books: Vec<RuleComic>,
    allowed: Vec<String>,
    blocked: Vec<String>,
    previous: Vec<RuleBookKey>,
) -> Vec<i32> {
    let words: Vec<_> = blocked
        .iter()
        .filter(|s| !blank(s))
        .map(|s| folded(s))
        .collect();
    let mut fresh = Vec::new();
    let mut repeat = Vec::new();
    for (index, book) in books.iter().enumerate() {
        let key = &book.key;
        if key.source_key == "local"
            || !allowed.contains(&key.source_key)
            || blank(&key.id)
            || blank(&book.title)
        {
            continue;
        }
        if !words.is_empty()
            && [&book.title, &book.subtitle, &book.description]
                .into_iter()
                .chain(&book.tags)
                .any(|field| {
                    let value = folded(field);
                    words.iter().any(|word| value.contains(word))
                })
        {
            continue;
        }
        if previous.contains(key) {
            repeat.push(index as i32);
        } else {
            fresh.push(index as i32);
        }
    }
    fresh.extend(repeat);
    fresh
}

/// Exclude history and downloaded copies by (source, id) before the display cap.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_picks(
    ordered: Vec<RuleBookKey>,
    read: Vec<RuleBookKey>,
    downloaded: Vec<RuleBookKey>,
) -> Vec<i32> {
    let unavailable: HashSet<_> = read.into_iter().chain(downloaded).collect();
    ordered
        .iter()
        .enumerate()
        .filter(|(_, key)| !unavailable.contains(*key))
        .take(10)
        .map(|(i, _)| i as i32)
        .collect()
}

/// Keep the user's aggregate source order. An explicit empty selection disables all.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn search_sources(available: Vec<String>, selected: Option<Vec<String>>) -> Vec<String> {
    let Some(selected) = selected else {
        return available;
    };
    let mut seen = HashSet::new();
    selected
        .into_iter()
        .filter(|s| available.contains(s) && seen.insert(s.clone()))
        .collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn search_keyword(source: String, keyword: String, language: String) -> String {
    if matches!(source.as_str(), "nhentai" | "ehentai")
        && matches!(language.as_str(), "chinese" | "english" | "japanese")
    {
        let text = keyword.trim_matches(space);
        if !text.is_empty() && !text.contains("language:") {
            return format!("{text} language:{language}");
        }
        return text.to_owned();
    }
    keyword
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn search_selection(defaults: Vec<String>, initial: Vec<String>) -> Vec<String> {
    if defaults.is_empty() {
        return initial;
    }
    let mut result = defaults;
    for (value, option) in result.iter_mut().zip(initial) {
        if !blank(&option) {
            *value = option;
        }
    }
    result
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn search_has_more(
    cursor_paged: bool,
    next: Option<String>,
    page: i32,
    max_page: Option<i32>,
    has_items: bool,
) -> bool {
    if cursor_paged {
        next.is_some_and(|n| !blank(&n))
    } else {
        max_page.map_or(has_items, |last| page < last)
    }
}

/// Chapter positions and groups are one-based. A supplied chapter ID is
/// authoritative, including when absent from the current directory.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn locate_chapter(
    chapters: Vec<RuleChapter>,
    id: Option<String>,
    ep: i32,
    group: Option<i32>,
) -> Option<i32> {
    if chapters.is_empty() {
        return None;
    }
    if let Some(id) = id {
        let mut matching = chapters
            .iter()
            .enumerate()
            .filter(|(_, ch)| ch.id.as_deref().unwrap_or_default() == id);
        let (first, ch) = matching.next()?;
        if ch.group == group {
            return Some(first as i32);
        }
        let mut unique = true;
        for (index, other) in matching {
            unique = false;
            if other.group == group {
                return Some(index as i32);
            }
        }
        return unique.then_some(first as i32);
    }
    let ordinal = ep.max(1);
    let index = (ordinal - 1) as usize;
    if group.is_none() {
        return Some(index.min(chapters.len() - 1) as i32);
    }
    let position = chapters
        .iter()
        .position(|c| c.group == group && c.ep == ordinal)
        .or_else(|| {
            chapters
                .get(index)
                .filter(|c| c.group == group)
                .map(|_| index)
        })
        .or_else(|| chapters.iter().rposition(|c| c.group == group))
        .unwrap_or(0);
    Some(position as i32)
}
