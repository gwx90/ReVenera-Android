//! Directory-only planning shared with Android. The host keeps its stream
//! handles and decoders. A plan contains indices, never extracted file paths.
use std::{cmp::Ordering, collections::HashSet};

pub(crate) const ENTRIES: usize = 65_536;
const NAMES: usize = 8 << 20;
pub(crate) const INDEX: usize = 32 << 20;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, PartialEq, serde::Deserialize)]
pub struct ArchiveChapter {
    pub title: String,
    /// Inclusive one-based bounds used in metadata.json and Android books.
    pub start: i32,
    pub end: i32,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq)]
pub struct ArchiveLayout {
    /// Zero-based positions in the host's original image list.
    pub pages: Vec<i32>,
    pub cover: i32,
    pub chapters: Vec<ArchiveChapter>,
}

#[derive(Default)]
pub(crate) struct Directory {
    seen: HashSet<String>,
    bytes: usize,
}

#[derive(Debug)]
pub(crate) enum Problem {
    Invalid,
    Limit,
}
use Problem::*;

impl Directory {
    pub(crate) fn register(&mut self, name: &str) -> Result<(), Problem> {
        if self.seen.len() >= ENTRIES || name.len() > 4096 || name.matches('/').count() > 64 {
            return Err(Limit);
        }
        self.bytes += name.len();
        if self.bytes > NAMES {
            return Err(Limit);
        }
        if name.contains('\\')
            || name.chars().any(char::is_control)
            || name.split('/').any(|s| {
                s.trim().is_empty()
                    || s == "."
                    || s == ".."
                    || (s.len() == 2 && s.ends_with(':') && s.as_bytes()[0].is_ascii_alphabetic())
            })
            || !self.seen.insert(name.to_lowercase())
        {
            return Err(Invalid);
        }
        Ok(())
    }
}

pub(crate) fn split(path: &str) -> (&str, &str) {
    path.rsplit_once('/').unwrap_or(("", path))
}

pub(crate) fn auxiliary(path: &str) -> bool {
    path.starts_with("__MACOSX/") || split(path).1.starts_with("._")
}

// Keep equal numeric words tied until the entire natural key matches.
// Comparing the significant digits directly avoids padded copies, integer
// overflow and incorrect ordering of page numbers longer than 20 digits.
fn natural(a: &str, b: &str) -> Ordering {
    let (mut left, mut right) = (a.as_bytes(), b.as_bytes());
    while let (Some(&x), Some(&y)) = (left.first(), right.first()) {
        if x.is_ascii_digit() && y.is_ascii_digit() {
            let digits = |s: &[u8]| s.iter().take_while(|c| c.is_ascii_digit()).count();
            let (m, n) = (digits(left), digits(right));
            let x = significant(&left[..m]);
            let y = significant(&right[..n]);
            let order = x.len().cmp(&y.len()).then_with(|| x.cmp(y));
            if order != Ordering::Equal {
                return order;
            }
            left = &left[m..];
            right = &right[n..];
        } else if x == y {
            left = &left[1..];
            right = &right[1..];
        } else {
            return x.cmp(&y);
        }
    }
    left.len().cmp(&right.len()).then_with(|| a.cmp(b))
}

fn significant(mut value: &[u8]) -> &[u8] {
    while let [b'0', rest @ ..] = value {
        value = rest;
    }
    value
}

// A cover in one chapter of a multi-chapter book is still a readable page.
fn is_cover(path: &str, common: &str) -> bool {
    let (folder, leaf) = split(path);
    (folder.is_empty() || folder == common)
        && leaf
            .rsplit_once('.')
            .is_some_and(|(stem, _)| stem.eq_ignore_ascii_case("cover"))
}

fn checked_ranges(rows: &mut [ArchiveChapter], count: i32) -> Result<(), Problem> {
    // Flutter used a chapter ordinal for "start". Only correct it if every
    // range is consistent and the resulting lengths cover the book exactly.
    let ordinal = rows
        .iter()
        .enumerate()
        .all(|(i, ch)| ch.start == i as i32 + 1);
    let mut next = 1;
    let mut bytes = 0usize;
    for ch in rows {
        if ch.start < 1 || ch.start > ch.end || ch.end > count || (!ordinal && ch.start != next) {
            return Err(Invalid);
        }
        let length = ch.end - ch.start + 1;
        ch.start = next;
        next += length;
        ch.end = next - 1;
        if ch.end > count {
            return Err(Invalid);
        }
        bytes = bytes.saturating_add(ch.title.len().saturating_mul(length as usize));
        if bytes > INDEX {
            return Err(Limit);
        }
    }
    if next != count + 1 {
        return Err(Invalid);
    }
    Ok(())
}

pub(crate) fn plan(
    images: &[String],
    mut chapters: Vec<ArchiveChapter>,
) -> Result<ArchiveLayout, Problem> {
    let mut pages = Vec::with_capacity(images.len());
    let mut common = None;
    for (i, name) in images.iter().enumerate() {
        if auxiliary(name) {
            continue;
        }
        let mut parent = common.unwrap_or_else(|| split(name).0);
        while !parent.is_empty()
            && !name
                .strip_prefix(parent)
                .is_some_and(|rest| rest.starts_with('/'))
        {
            parent = split(parent).0;
        }
        common = Some(parent);
        pages.push(i as i32);
    }
    let common = common.ok_or(Invalid)?;
    let by_id = |i: i32| images[i as usize].as_str();
    let mut covers = pages
        .iter()
        .enumerate()
        .filter(|(_, &i)| is_cover(by_id(i), common));
    let cover = covers.next().map(|(i, _)| i);
    if covers.next().is_some() {
        return Err(Invalid);
    }
    let cover = cover.map(|i| pages.swap_remove(i));
    pages.sort_unstable_by(|&a, &b| {
        let (dir1, leaf1) = split(by_id(a));
        let (dir2, leaf2) = split(by_id(b));
        natural(dir1, dir2).then_with(|| natural(leaf1, leaf2))
    });
    let first = *pages.first().ok_or(Invalid)?;
    let count = pages.len() as i32;
    if chapters.is_empty() {
        let mut start = 1;
        for group in pages.chunk_by(|&a, &b| split(by_id(a)).0 == split(by_id(b)).0) {
            let folder = split(by_id(group[0])).0;
            let end = start + group.len() as i32 - 1;
            if !folder.is_empty() || end != count {
                chapters.push(ArchiveChapter {
                    title: folder.into(),
                    start,
                    end,
                });
            }
            start = end + 1;
        }
    } else {
        checked_ranges(&mut chapters, count)?;
    }
    Ok(ArchiveLayout {
        pages,
        cover: cover.unwrap_or(first),
        chapters,
    })
}

/// Pass only the image members supported by the platform's decoder. Invalid
/// names, duplicate keys, empty books and incomplete chapter ranges fail closed.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn archive_layout(images: Vec<String>, chapters: Vec<ArchiveChapter>) -> Option<ArchiveLayout> {
    if images.len() > ENTRIES || chapters.len() > images.len() {
        return None;
    }
    let mut names = Directory::default();
    for name in &images {
        names.register(name).ok()?;
    }
    plan(&images, chapters).ok()
}
