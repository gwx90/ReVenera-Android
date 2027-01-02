//! Reading decisions use logical, zero-based indices. A host owns I/O and the
//! direction in which pages are drawn. Neither titles nor URLs are persisted here.
use sha2::{Digest, Sha256};
use std::collections::HashMap;

pub(crate) fn pair(first: &str, second: &str) -> String {
    // The byte length, not the Unicode scalar count, is part of the backup format.
    let mut hash = Sha256::new();
    hash.update(format!("{}:", first.len()));
    hash.update(first);
    hash.update(second);
    format!("{:x}", hash.finalize())
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_identity(first: String, second: String) -> String {
    pair(&first, &second)
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct ReaderChapter {
    pub group: String,
    pub id: String,
    /// A host may also recognize a pre-portable digest. Empty means absent.
    pub legacy: String,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct ReaderMark {
    pub key: String,
    pub page: i32,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ReaderTargetKind {
    Manual,
    Unread,
    Resumed,
    Missing,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReaderTarget {
    pub index: i32,
    pub page: i32,
    pub kind: ReaderTargetKind,
}

fn unique(mut indices: impl Iterator<Item = usize>) -> Option<usize> {
    let first = indices.next()?;
    indices.next().is_none().then_some(first)
}

/// Build one directory for a batch of marks. Never let a duplicate replace
/// an ambiguous match. An exact group always has priority over a plain ID.
struct Directory {
    exact: HashMap<String, i32>,
    plain: HashMap<String, i32>,
}

impl Directory {
    fn new(chapters: &[ReaderChapter], complete: bool) -> Self {
        fn register(map: &mut HashMap<String, i32>, key: String, index: i32) {
            let prior = map.entry(key).or_insert(index);
            if *prior != index {
                *prior = -1;
            }
        }
        let mut exact = Default::default();
        let mut plain = Default::default();
        for (i, chapter) in chapters.iter().enumerate() {
            register(&mut exact, pair(&chapter.group, &chapter.id), i as i32);
            if !chapter.legacy.is_empty() {
                register(&mut exact, chapter.legacy.clone(), i as i32);
            }
            if complete {
                register(&mut plain, pair("", &chapter.id), i as i32);
            }
        }
        Self { exact, plain }
    }

    fn preferred<'a>(&self, count: usize, keys: impl Iterator<Item = &'a str>) -> Vec<i32> {
        let mut matches = vec![-1; count];
        let mut exact = vec![false; count];
        for (i, key) in keys.enumerate() {
            let Ok(index) = usize::try_from(self.locate(key)) else {
                continue;
            };
            // Newest first, but a saved position for a known volume takes
            // precedence over one saved without a volume in a legacy build.
            let precise = self.exact.contains_key(key);
            if matches[index] < 0 || (precise && !exact[index]) {
                matches[index] = i as i32;
                exact[index] = precise;
            }
        }
        matches
    }

    fn locate(&self, key: &str) -> i32 {
        self.exact
            .get(key)
            .or_else(|| self.plain.get(key))
            .copied()
            .unwrap_or(-1)
    }
}

/// Result indices correspond to the supplied keys, including missing or
/// ambiguous entries (-1). Hosts retain the latter for a later full catalog.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_positions(
    chapters: Vec<ReaderChapter>,
    keys: Vec<String>,
    complete: bool,
) -> Vec<i32> {
    if keys.is_empty() {
        return vec![];
    }
    let directory = Directory::new(&chapters, complete);
    keys.iter().map(|key| directory.locate(key)).collect()
}

/// The other direction, for painting a whole chapter list in one pass.
/// Each chapter gets its preferred input mark or -1 for a fresh start.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_chapter_marks(
    chapters: Vec<ReaderChapter>,
    keys: Vec<String>,
    complete: bool,
) -> Vec<i32> {
    if keys.is_empty() {
        return vec![-1; chapters.len()];
    }
    Directory::new(&chapters, complete).preferred(chapters.len(), keys.iter().map(String::as_str))
}

/// The newest mark determines which chapter to open. After an ID-only match,
/// an older exact position for the same volume still wins over an imprecise one.
/// A partial catalog cannot prove uniqueness across volumes.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_target(
    chapters: Vec<ReaderChapter>,
    marks: Vec<ReaderMark>,
    complete: bool,
    selected: Option<i32>,
) -> ReaderTarget {
    use ReaderTargetKind::*;
    let missing = ReaderTarget {
        index: -1,
        page: 0,
        kind: Missing,
    };
    let directory = (!marks.is_empty()).then(|| Directory::new(&chapters, complete));
    let (index, kind) = if let Some(index) = selected {
        (index, Manual)
    } else if let Some((directory, latest)) = directory.as_ref().zip(marks.first()) {
        (directory.locate(&latest.key), Resumed)
    } else {
        (0, Unread)
    };
    if !(0..chapters.len() as i32).contains(&index) {
        return missing;
    }
    let point = directory.and_then(|directory| {
        let indices = directory.preferred(chapters.len(), marks.iter().map(|m| m.key.as_str()));
        marks.get(indices[index as usize] as usize)
    });
    ReaderTarget {
        index,
        page: point.map_or(0, |mark| mark.page.max(0)),
        kind,
    }
}

/// Page paths can be reused across books. Never match two different pages by
/// ordinal when a stable key is available.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_bookmark_key(book: String, key: String, page: i32) -> String {
    if key.is_empty() {
        pair(&book, &format!("page:{}", page.max(0)))
    } else {
        pair(&book, &format!("key:{key}"))
    }
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_bookmark(keys: Vec<String>, saved: String) -> Option<i32> {
    saved_position(keys.iter().map(String::as_str), &saved).map(|i| i as i32)
}

pub(crate) fn saved_position<'a>(
    keys: impl Iterator<Item = &'a str>,
    saved: &str,
) -> Option<usize> {
    if saved.is_empty() {
        return None;
    }
    unique(
        keys.enumerate()
            .filter_map(|(i, key)| (key == saved).then_some(i)),
    )
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_page_number(page: i32, from_one: bool, to_one: bool) -> i32 {
    (page.max(0) - i32::from(from_one))
        .max(0)
        .saturating_add(i32::from(to_one))
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_page(page: i32, total: i32) -> i32 {
    page.clamp(0, total.max(1) - 1)
}

/// None stops scrolling. -1 and total request the last and first page of the
/// adjacent chapters respectively. Only explicit input can cross a boundary.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_step(
    page: i32,
    total: i32,
    delta: i32,
    automatic: bool,
    can_previous: bool,
    can_next: bool,
) -> Option<i32> {
    if !(0..total).contains(&page) || delta == 0 {
        return None;
    }
    let next = page.saturating_add(delta);
    match next {
        v if (0..total).contains(&v) => Some(v),
        _ if automatic => None,
        v if v < 0 && can_previous => Some(-1),
        v if v >= total && can_next => Some(total),
        _ => None,
    }
}

/// The caller supplies the logical directory, independent of display sort order.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_adjacent(groups: Vec<Option<i32>>, index: i32, delta: i32) -> Option<i32> {
    let target = index.checked_add(delta)?;
    let current = groups.get(index as usize)?;
    (current == groups.get(target as usize)? && delta != 0).then_some(target)
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ReaderSpread {
    pub first: i32,
    pub count: i32,
    pub previous: i32,
    pub next: i32,
    pub auto_next: i32,
}

/// A restored page starts its own spread. At a chapter boundary stepping back
/// must show the preceding odd tail alone, without stealing a page from it.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_spread(
    page: i32,
    total: i32,
    starts: Vec<i32>,
    columns: i32,
    first_single: bool,
) -> ReaderSpread {
    if !(0..total).contains(&page) {
        return ReaderSpread {
            first: -1,
            count: 0,
            previous: -1,
            next: -1,
            auto_next: -1,
        };
    }
    let width = columns.max(1);
    let mut start = 0;
    let mut end = total;
    let mut before = 0;
    for pos in starts {
        if pos < page {
            before = before.max(pos);
        }
        if pos <= page {
            start = start.max(pos);
        } else {
            end = end.min(pos);
        }
    }
    let count = if first_single && page == start {
        1
    } else {
        width.min(end - page)
    };
    let previous = if page == 0 {
        -1
    } else {
        let lead = before + i32::from(first_single);
        if lead >= page {
            before
        } else if start == page {
            lead + ((page - lead - 1) / width) * width
        } else {
            lead.max(page - width)
        }
    };
    let next = page + count;
    ReaderSpread {
        first: page,
        count,
        previous,
        next: if next < total { next } else { -1 },
        auto_next: if next < end { next } else { -1 },
    }
}

/// Fixed-grid viewers address screens, while history always stores source pages.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_screen(page: i32, columns: i32, first_single: bool) -> i32 {
    let lead = i32::from(first_single);
    if page < lead {
        0
    } else {
        lead + (page - lead) / columns.max(1)
    }
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_screen_start(screen: i32, columns: i32, first_single: bool) -> i32 {
    let lead = i32::from(first_single);
    if screen < lead {
        0
    } else {
        (screen - lead)
            .saturating_mul(columns.max(1))
            .saturating_add(lead)
    }
}

/// Each field independently inherits. Values such as false, 0 and "" override
/// the parent, only absence means inherit. No platform enum is parsed here.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_preferences(
    global: Vec<Option<String>>,
    device: Vec<Option<String>>,
    book: Vec<Option<String>>,
) -> Vec<Option<String>> {
    reader_layers(global, device, book)
}

pub fn reader_layers<T>(
    mut global: Vec<Option<T>>,
    device: Vec<Option<T>>,
    book: Vec<Option<T>>,
) -> Vec<Option<T>> {
    global.resize_with(global.len().max(device.len()).max(book.len()), || None);
    for layer in [device, book] {
        for (slot, value) in global.iter_mut().zip(layer) {
            if value.is_some() {
                *slot = value;
            }
        }
    }
    global
}

/// Resolve an Android shelf snapshot without treating the downloaded chapters
/// as a complete catalog. Only the shelf may explicitly open another available
/// chapter, always at its first page. An online resume never calls this policy.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_shelf(
    chapters: Vec<crate::RuleChapter>,
    downloaded: Vec<bool>,
    saved: Option<crate::RuleChapter>,
    page: i32,
) -> Option<ReaderTarget> {
    if chapters.len() != downloaded.len() {
        return None;
    }
    let index = saved.and_then(|old| {
        if let Some(id) = old.id.filter(|s| !crate::rules::blank(s)) {
            crate::locate_chapter(chapters, Some(id), old.ep, old.group)
        } else if old.group.is_some() {
            chapters
                .iter()
                .position(|ch| ch.group == old.group && ch.ep == old.ep)
                .map(|i| i as i32)
        } else {
            old.ep.checked_sub(1)
        }
    });
    if let Some(i) = index.filter(|&i| downloaded.get(i as usize) == Some(&true)) {
        return Some(ReaderTarget {
            index: i,
            page: reader_page_number(page, true, false),
            kind: ReaderTargetKind::Resumed,
        });
    }
    downloaded.iter().position(|&ok| ok).map(|i| ReaderTarget {
        index: i as i32,
        page: 0,
        kind: ReaderTargetKind::Unread,
    })
}

/// Repeated IDs are scoped to a stable volume name when one is known.
/// Older Android rows use an ordinal and the unpadded Base64 wire format.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_mark_id(
    id: Option<String>,
    duplicate_group: Option<i32>,
    volume: Option<String>,
) -> Option<String> {
    use base64::{engine::general_purpose::STANDARD_NO_PAD, Engine};
    let id = id.filter(|id| !crate::rules::blank(id))?;
    if let Some(name) = volume {
        return Some(format!("vol:{}", pair(&name, &id)));
    }
    let group = duplicate_group.map(|g| g.to_string()).unwrap_or_default();
    Some(format!("eid:{group}:{}", STANDARD_NO_PAD.encode(id)))
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_repeated_ids(ids: Vec<String>) -> Vec<String> {
    let mut seen = std::collections::HashSet::new();
    let mut repeated = std::collections::BTreeSet::new();
    for id in ids {
        if seen.contains(&id) {
            repeated.insert(id);
        } else {
            seen.insert(id);
        }
    }
    repeated.into_iter().collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_current(
    saved: crate::RuleChapter,
    chapter: crate::RuleChapter,
    repeated: bool,
) -> bool {
    if saved.id.as_deref().is_none_or(crate::rules::blank) {
        saved.group == chapter.group && saved.ep == chapter.ep
    } else {
        saved.id == chapter.id && (!repeated || saved.group == chapter.group)
    }
}

/// Membership probes are performed by the host so rendering N rows doesn't
/// marshal N copies of the entire history through FFI.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_is_read(
    saved: crate::RuleChapter,
    chapter: crate::RuleChapter,
    repeated: bool,
    stable_mark: bool,
    ordinal_mark: bool,
    saved_mark: bool,
) -> bool {
    if stable_mark {
        return true;
    }
    if !saved_mark || saved.id.as_deref().is_none_or(crate::rules::blank) {
        return ordinal_mark;
    }
    (ordinal_mark && (saved.group != chapter.group || saved.ep != chapter.ep))
        || reader_current(saved, chapter, repeated)
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reader_mark_read(
    mut marks: Vec<String>,
    chapter: crate::RuleChapter,
    repeated: bool,
    preserve_only: bool,
    volume: Option<String>,
) -> Vec<String> {
    let ordinal = match chapter.group {
        Some(g) => format!("{g}-{}", chapter.ep),
        None => chapter.ep.to_string(),
    };
    let group = chapter.group.filter(|_| repeated);
    let volume = volume.filter(|_| repeated);
    let old_key = if volume.is_some() && group.is_some() {
        reader_mark_id(chapter.id.clone(), group, None)
    } else {
        None
    };
    if preserve_only
        && !marks.contains(&ordinal)
        && !old_key.as_ref().is_some_and(|k| marks.contains(k))
    {
        return marks;
    }
    let key = reader_mark_id(chapter.id, group, volume).unwrap_or_else(|| ordinal.clone());
    if key != ordinal {
        marks.retain(|mark| mark != &ordinal && Some(mark) != old_key.as_ref());
    }
    if !marks.contains(&key) {
        marks.push(key);
    }
    marks
}
