//! Folder, picture and update decisions shared by Room and SourceShelf.
//! The host must apply each plan against the same membership it inspected.
use crate::{ReaderChapter, RuleBookKey};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use std::collections::HashSet;

/// Android stores the folder limit in UTF-16 code units. Never cut a surrogate
/// pair when leaving room for the suffix of an imported folder.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_folder(name: String, suffix: Option<i32>) -> Option<String> {
    let base = name.trim();
    if base.is_empty() || base.chars().any(char::is_control) || base.encode_utf16().count() > 128 {
        return None;
    }
    let Some(n) = suffix else {
        return Some(base.into());
    };
    if n < 0 {
        return None;
    }
    let tail = format!("({n})");
    let mut used = tail.len();
    let mut result: String = base
        .chars()
        .take_while(|ch| {
            used += ch.len_utf16();
            used <= 128
        })
        .collect();
    result.push_str(&tail);
    Some(result)
}

/// True means the first edge, false the last. A repeated insertion or a
/// chapter change inside a visit never displaces an existing book.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_edge(setting: String, repeated: bool) -> Option<bool> {
    if repeated {
        return None;
    }
    match setting.as_str() {
        "first" | "start" => Some(true),
        "last" | "end" => Some(false),
        _ => None,
    }
}

/// Stable source-order selection. A move still removes the original when
/// the destination already contains a copy, but leaves that copy untouched.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_insertions(books: Vec<RuleBookKey>, existing: Vec<RuleBookKey>) -> Vec<i32> {
    let mut seen: HashSet<_> = existing.into_iter().collect();
    books
        .into_iter()
        .enumerate()
        .filter_map(|(i, key)| seen.insert(key).then_some(i as i32))
        .collect()
}

// The legacy image table has one opaque chapter ID and a flat ordinal. Only
// repeated IDs need a group. Escape a literal marker as well, keeping ordinary
// IDs unchanged for older databases. Never send an encoded ID to the source.
const EPISODE: &str = "~revenera-picture-v1~";

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_episode(id: String, group: Option<String>) -> String {
    if group.is_none() && !id.starts_with(EPISODE) {
        return id;
    }
    let encoded = serde_json::to_vec(&(group, id)).expect("string tuple");
    format!("{EPISODE}{}", URL_SAFE_NO_PAD.encode(encoded))
}

fn episode(value: &str) -> Option<(Option<String>, String)> {
    let bytes = URL_SAFE_NO_PAD.decode(value.strip_prefix(EPISODE)?).ok()?;
    serde_json::from_slice(&bytes).ok()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_source_id(saved: String) -> String {
    episode(&saved).map(|(_, id)| id).unwrap_or(saved)
}

/// Page and fallback ordinals here are one-based. A chapter ID survives
/// reordering, a missing ID must retain the old flat position.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_picture_key(book: RuleBookKey, saved: String, flat: i32, page: i32) -> String {
    let slot = if saved.trim().is_empty() { flat } else { 0 };
    let identity = crate::reader::pair(&book.source_key, &book.id);
    crate::reader::pair(&identity, &format!("{slot}:{page}:{saved}"))
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Eq, PartialEq)]
pub struct FavoriteLocation {
    pub index: i32,
    pub group: i32,
    pub ep: i32,
}

/// Index is zero-based, group and episode are one-based. An exact grouped
/// bookmark may never fall back to another volume with the same chapter ID.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn favorite_location(
    chapters: Vec<ReaderChapter>,
    saved: String,
    flat: i32,
    local: bool,
) -> Option<FavoriteLocation> {
    let (group, id) = episode(&saved).unwrap_or((None, saved));
    if chapters.is_empty() {
        return (flat == 1 && group.is_none() && (id.trim().is_empty() || id == "0" || id == "1"))
            .then_some(FavoriteLocation {
                index: 0,
                group: 0,
                ep: 1,
            });
    }
    let index = if group.is_none() && id.trim().is_empty() && !local {
        usize::try_from(flat.checked_sub(1)?)
            .ok()
            .filter(|&n| n < chapters.len())?
    } else {
        let id = if group.is_none() && id.trim().is_empty() {
            flat.to_string()
        } else {
            id
        };
        let mut exact = chapters
            .iter()
            .enumerate()
            .filter(|(_, ch)| ch.id == id && group.as_ref().is_none_or(|g| g == &ch.group));
        let index = exact.next()?.0;
        if exact.next().is_some() {
            return None;
        }
        index
    };
    let mut section = 0;
    let mut offset = 0;
    let grouped = chapters.iter().any(|ch| !ch.group.is_empty());
    if grouped {
        section = 1;
        for pos in 1..=index {
            if chapters[pos].group != chapters[pos - 1].group {
                section += 1;
                offset = pos;
            }
        }
    }
    Some(FavoriteLocation {
        index: index as i32,
        group: section,
        ep: (index - offset + 1) as i32,
    })
}

// Some sources put the date in a localized tag and others use unpadded days.
fn calendar(value: &str) -> Option<(u16, u8, u8)> {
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

/// Empty label identifies updateTime. Tag callers supply the actual label.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn follow_day(value: String, label: String) -> Option<String> {
    if !matches!(
        label.to_ascii_lowercase().as_str(),
        "" | "更新" | "更新时间" | "更新時間" | "最后更新" | "最後更新" | "update" | "last update"
    ) {
        return None;
    }
    let (y, m, d) = calendar(&value)?;
    Some(format!("{y:04}-{m:02}-{d:02}"))
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Eq, PartialEq)]
pub struct FollowChange {
    pub stamp: String,
    pub remote: Option<i64>,
    pub updated: bool,
}

/// A date or chapter list first establishes a baseline. Explicit relay
/// revisions are notifications, and may advance within the same calendar day.
/// A duplicate or older relay response must not alter either timestamp.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn follow_change(
    old: String,
    next: String,
    previous_remote: Option<i64>,
    remote: Option<i64>,
    known: Vec<String>,
    observed: Vec<String>,
) -> Option<FollowChange> {
    follow_delta(&old, &next, previous_remote, remote, &known, &observed)
}

pub(crate) fn follow_delta(
    old: &str,
    next: &str,
    previous_remote: Option<i64>,
    remote: Option<i64>,
    known: &[String],
    observed: &[String],
) -> Option<FollowChange> {
    if remote.is_some_and(|r| r <= previous_remote.unwrap_or(0)) {
        return None;
    }
    let (advance, newer) = match (calendar(old), calendar(next)) {
        (Some(a), Some(b)) => (b > a, b > a),
        (None, Some(_)) => (true, false),
        (Some(_), None) => (false, false),
        _ => match (old.parse::<u64>(), next.parse::<u64>()) {
            (Ok(a), Ok(b)) => (b > a, b > a),
            (Err(_), Ok(_)) => (true, false),
            _ => (false, false),
        },
    };
    let known: HashSet<_> = known.iter().collect();
    let added = !known.is_empty() && observed.iter().any(|chapter| !known.contains(chapter));
    Some(FollowChange {
        stamp: if advance { next } else { old }.to_owned(),
        remote: remote.or(previous_remote),
        updated: remote.is_some() || newer || added,
    })
}
