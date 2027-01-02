//! Android .venera and .picadata decisions. Database cursors, file handles
//! and the recovery marker stay with the host that owns the live library.
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq, Eq)]
pub struct NativeBackupPlan {
    /// Parents before children for insert and snapshot. Delete in reverse.
    pub tables: Vec<String>,
    /// Snapshot these files before publishing any of the replacements.
    pub replace: Vec<String>,
    /// These incoming files have no predecessor. Remove them on rollback.
    pub add: Vec<String>,
}

const LIBRARY: &[&str] = &[
    "history",
    "image_favorite_comics",
    "image_favorite_items",
    "favorite_folders",
    "favorite_items",
];

/// A native version refers to the archive projection, not the Room schema.
/// Earlier Flutter archives and private rollback snapshots are partial.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn native_backup_plan(
    version: Option<i32>,
    available: Vec<String>,
    remote: bool,
    incoming: Vec<String>,
    existing: Vec<String>,
) -> Option<NativeBackupPlan> {
    let has = |table: &str| available.iter().any(|name| name == table);
    let mut tables: Vec<String> = LIBRARY
        .iter()
        .filter(|name| has(name))
        .map(|name| name.to_string())
        .collect();
    if version.is_some() && (version != Some(1) || tables.len() != LIBRARY.len())
        || has("image_favorite_comics") != has("image_favorite_items")
        || has("favorite_folders") != has("favorite_items")
    {
        return None;
    }
    // The optional child table extends v1 without requiring a migration
    // before restoring a pre-v4 archive. A child-only snapshot is unsafe.
    if has("chapter_progress") {
        if !has("history") {
            return None;
        }
        tables.insert(1, "chapter_progress".into());
    }
    if !remote && has("cookies") {
        tables.push("cookies".into());
    }
    let existing: HashSet<_> = existing.into_iter().collect();
    let mut seen = HashSet::new();
    let mut replace = vec![];
    let mut add = vec![];
    for name in incoming {
        if name.contains(['/', '\\', ':'])
            || name.chars().any(char::is_control)
            || !seen.insert(name.clone())
            || !(name.ends_with(".js") || name.ends_with(".data"))
        {
            return None;
        }
        if remote && name.ends_with(".data") {
            continue;
        }
        if existing.contains(&name) {
            replace.push(name);
        } else {
            add.push(name);
        }
    }
    Some(NativeBackupPlan {
        tables,
        replace,
        add,
    })
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq, Eq)]
pub struct LegacyPosition {
    pub ep: i32,
    pub page: i32,
    pub group: Option<i32>,
    pub read: String,
    pub total: Option<i32>,
    pub eid: Option<String>,
    /// Consult only the live row with the same (source, comic ID) in this case.
    pub metadata_only: bool,
}

/// Never infer the current chapter from the unordered set of read episodes.
/// Check SQLite's signed 64-bit values before narrowing them for Room.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn legacy_position(
    ep: Option<i64>,
    page: Option<i64>,
    group: Option<i64>,
    read: Option<String>,
    total: Option<i64>,
    eid: Option<String>,
    pica: bool,
) -> Option<LegacyPosition> {
    let ordinal = |x: Option<i64>| x.filter(|&n| n > 0).map(i32::try_from).transpose().ok();
    let ep = ordinal(ep)?;
    let page = ordinal(page)?;
    let group = ordinal(group)?;
    let eid = eid.filter(|s| !s.trim().is_empty());
    let metadata_only = ep.is_none() && page.is_none() && group.is_none() && eid.is_none();
    let ep = ep.unwrap_or(1);
    Some(LegacyPosition {
        ep,
        page: page.unwrap_or(1),
        group,
        read: read.unwrap_or_else(|| {
            if pica && !metadata_only {
                ep.to_string()
            } else {
                String::new()
            }
        }),
        total: ordinal(total)?,
        eid,
        metadata_only,
    })
}

pub(crate) fn android_hash(key: &str) -> u32 {
    let mut h = 0u32;
    for c in key.encode_utf16() {
        h = h.wrapping_add(c as u32);
        h = h.wrapping_add(h << 10);
        h ^= h >> 6;
    }
    h = h.wrapping_add(h << 3);
    h ^= h >> 11;
    h.wrapping_add(h << 15)
}

/// Pica's history and favorites used different numeric enums. Flutter
/// exports use signed or Smi-masked Dart hashes. A collision is ambiguous.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn legacy_source(number: i32, pica: bool, history: bool, known: Vec<String>) -> Option<String> {
    match (pica, number) {
        (false, 0) => Some("local".into()),
        (true, 0) => Some("picacg".into()),
        (true, 1) => Some("ehentai".into()),
        (true, 2) => Some("jm".into()),
        (true, 3) => Some("hitomi".into()),
        (true, 4) => Some("wnacg".into()),
        (true, n) if n == if history { 5 } else { 6 } => Some("nhentai".into()),
        _ => {
            let mut found = known.into_iter().filter(|key| {
                let hash = android_hash(key);
                hash as i32 == number || (hash & 0x3fff_ffff) as i32 == number
            });
            let first = found.next()?;
            found.all(|other| other == first).then_some(first)
        }
    }
}
