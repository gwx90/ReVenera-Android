//! Home feeds consume snapshots only. The host keeps file handles, consent UI,
//! clocks, credentials and the final navigation or network operation.
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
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
            (included
                && !(unread_only && book.read)
                && !book.source.is_empty()
                && !book.id.is_empty()
                && seen.insert((&book.source, &book.id)))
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
