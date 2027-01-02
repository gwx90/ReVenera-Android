//! Home feeds consume snapshots only. The host keeps file handles, consent UI,
//! clocks, credentials and the final navigation or network operation.
use crate::{RuleBookKey, RuleComic};
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
#[cfg_attr(
    feature = "shelf",
    derive(serde::Deserialize, serde::Serialize),
    serde(deny_unknown_fields)
)]
pub struct HomeBook {
    pub source: String,
    pub id: String,
    pub favorite: bool,
    pub history: bool,
    pub read: bool,
    pub opens: i64,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Default, PartialEq, Eq)]
#[cfg_attr(
    feature = "shelf",
    derive(serde::Deserialize, serde::Serialize),
    serde(deny_unknown_fields)
)]
pub struct HomeSelection {
    pub indices: Vec<i32>,
    pub total: i32,
}

/// Local civil calendar days since 1970-01-01. A batch is a full page of
/// results. UTF-8 ordering also breaks ties without a locale or input-order bias.
#[allow(clippy::too_many_arguments)]
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn home_local(
    books: Vec<HomeBook>,
    scope: String,
    unread_only: bool,
    ranking: bool,
    day: i32,
    seed: i32,
    limit: i32,
    batch: i32,
) -> HomeSelection {
    if limit <= 0 || batch < 0 {
        return HomeSelection::default();
    }
    let mut seen = HashSet::new();
    let mut indices: Vec<_> = books
        .iter()
        .enumerate()
        .filter_map(|(index, book)| {
            let included = match scope.as_str() {
                "library" => true,
                "favorites" => book.favorite,
                "history" => book.history,
                _ => false,
            };
            if !included
                || (unread_only && book.read)
                || book.source.is_empty()
                || book.id.is_empty()
            {
                return None;
            }
            seen.insert((&book.source, &book.id))
                .then_some(index as i32)
        })
        .collect();
    indices.sort_unstable_by_key(|&index| {
        let b = &books[index as usize];
        (
            std::cmp::Reverse(if ranking { b.opens.max(0) } else { 0 }),
            &b.source,
            &b.id,
        )
    });
    let total = indices.len() as i32;
    if !ranking && total > 0 {
        let offset = i64::from(day) + i64::from(seed) + i64::from(batch) * i64::from(limit);
        indices.rotate_left(offset.rem_euclid(i64::from(total)) as usize);
    }
    indices.truncate(limit as usize);
    HomeSelection { indices, total }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, PartialEq, Eq)]
#[cfg_attr(
    feature = "shelf",
    derive(serde::Deserialize, serde::Serialize),
    serde(deny_unknown_fields)
)]
pub struct ModuleAccess {
    pub instance: String,
    pub revision: String,
    pub capability: String,
    pub scope: String,
    pub actions: Vec<String>,
    pub enabled: bool,
    pub granted: bool,
}

pub(crate) fn provider_policy(capability: &str) -> Option<(&'static str, &'static [&'static str])> {
    Some(match capability {
        "data.recent-reading" => ("history.read", &["open-details", "resume"]),
        "data.shortcut-counts" => ("shortcuts.read", &["open-shortcut"]),
        "data.daily-recommendations" => ("recommendations.read", &["open-details"]),
        "data.source-ranking" => ("ranking.query", &["query-ranking", "open-details"]),
        _ => return None,
    })
}

/// Compare the rendered instance with the host's live, visible snapshot. A
/// sibling's unrelated grant or package-store transaction is not a revision.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn home_permits(
    rendered: ModuleAccess,
    current: Option<ModuleAccess>,
    editing: bool,
    action: String,
    external_allowed: bool,
) -> bool {
    if editing
        || current.as_ref() != Some(&rendered)
        || !rendered.enabled
        || !rendered.granted
        || rendered.instance.is_empty()
        || rendered.revision.is_empty()
        || !rendered.actions.contains(&action)
    {
        return false;
    }
    let local = matches!(rendered.scope.as_str(), "library" | "history" | "favorites");
    match rendered.capability.as_str() {
        "local.daily" => local && matches!(action.as_str(), "read" | "open-details" | "refresh"),
        "local.ranking" => local && matches!(action.as_str(), "read" | "open-details"),
        "online.daily" | "online.ranking" => {
            !crate::rules::blank(&rendered.scope)
                && rendered.scope != "local"
                && (matches!(action.as_str(), "read" | "refresh" | "open-details")
                    || (rendered.capability == "online.ranking" && action == "query-ranking"))
        }
        cap => {
            external_allowed
                && provider_policy(cap)
                    .is_some_and(|(_, actions)| actions.contains(&action.as_str()))
                && if cap == "data.source-ranking" {
                    !rendered.scope.trim().is_empty()
                } else {
                    rendered.scope.is_empty()
                }
        }
    }
}

/// Filter by the source-qualified key before applying a display limit. Remote
/// charts already carry the provider's rank, so never re-sort them by title.
#[allow(clippy::too_many_arguments)]
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn home_online(
    books: Vec<RuleComic>,
    allowed: Vec<String>,
    blocked: Vec<String>,
    read: Vec<RuleBookKey>,
    downloaded: Vec<RuleBookKey>,
    ranking: bool,
    day: i32,
    seed: i32,
    limit: i32,
    batch: i32,
) -> HomeSelection {
    daily_refresh(
        books,
        allowed,
        blocked,
        read,
        downloaded,
        ranking,
        day,
        seed,
        limit,
        batch,
        vec![],
    )
}

/// On a manual refresh the allowed pool may have changed since the last
/// snapshot. Prefer unseen titles even when rotation alone would overlap.
#[allow(clippy::too_many_arguments)]
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_refresh(
    books: Vec<RuleComic>,
    allowed: Vec<String>,
    blocked: Vec<String>,
    read: Vec<RuleBookKey>,
    downloaded: Vec<RuleBookKey>,
    ranking: bool,
    day: i32,
    seed: i32,
    limit: i32,
    batch: i32,
    previous: Vec<RuleBookKey>,
) -> HomeSelection {
    if limit <= 0 || batch < 0 {
        return HomeSelection::default();
    }
    let keys: Vec<_> = books.iter().map(|b| b.key.clone()).collect();
    let mut excluded: HashSet<_> = if ranking {
        HashSet::new()
    } else {
        read.into_iter().chain(downloaded).collect()
    };
    let mut indices: Vec<_> = crate::daily_eligible(books, allowed, blocked, vec![])
        .into_iter()
        .filter_map(|index| {
            excluded
                .insert(keys[index as usize].clone())
                .then_some(index as usize)
        })
        .collect();
    let total = indices.len() as i32;
    if !ranking && total > 0 {
        crate::rules::shuffle(&mut indices, day.wrapping_mul(0x045d9f3b) ^ seed);
        indices.rotate_left((i64::from(batch) * i64::from(limit) % i64::from(total)) as usize);
        if !previous.is_empty() {
            let seen: HashSet<_> = previous.into_iter().collect();
            indices.sort_by_key(|&index| seen.contains(&keys[index]));
        }
    }
    HomeSelection {
        indices: indices
            .into_iter()
            .take(limit as usize)
            .map(|index| index as i32)
            .collect(),
        total,
    }
}
