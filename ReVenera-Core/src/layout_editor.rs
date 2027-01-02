//! Placement is independent of the native storage format and local permissions.
use crate::{valid_id, LayoutConfig, LAYOUT_VERSION};
use std::collections::{HashMap, HashSet};

pub const MAX_LAYOUT_INSTANCES: usize = 128;

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn layout_limit() -> i32 {
    MAX_LAYOUT_INSTANCES as i32
}

/// A host determines trust from the implementation, never from a module manifest.
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LayoutCandidate {
    pub id: String,
    pub api_version: i32,
    pub default_order: Option<i32>,
    pub built_in: bool,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LayoutRejection {
    IncompatibleVersion,
    InvalidId,
    DuplicateId,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LayoutRegistry {
    pub registered: Vec<i32>,
    pub rejected: HashMap<i32, LayoutRejection>,
}

/// Group only compatible implementations. A collision is ambiguous unless
/// exactly one of the candidates is a trusted built-in.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn register_layout(candidates: Vec<LayoutCandidate>) -> LayoutRegistry {
    let mut groups: HashMap<&str, Vec<usize>> = HashMap::new();
    let mut rejected = HashMap::new();
    for (index, candidate) in candidates.iter().enumerate() {
        if candidate.api_version != 1 {
            rejected.insert(index as i32, LayoutRejection::IncompatibleVersion);
        } else if !valid_id(&candidate.id) {
            rejected.insert(index as i32, LayoutRejection::InvalidId);
        } else {
            groups.entry(&candidate.id).or_default().push(index);
        }
    }
    let mut registered = Vec::new();
    for group in groups.values() {
        let mut trusted = group.iter().filter(|&&i| candidates[i].built_in);
        let winner = match group[..] {
            [only] => Some(only),
            _ => trusted.next().copied().filter(|_| trusted.next().is_none()),
        };
        for &index in group {
            if Some(index) == winner {
                registered.push(index as i32);
            } else {
                rejected.insert(index as i32, LayoutRejection::DuplicateId);
            }
        }
    }
    registered.sort_by_key(|&i| {
        let module = &candidates[i as usize];
        (module.default_order.unwrap_or(i32::MAX), &module.id)
    });
    LayoutRegistry {
        registered,
        rejected,
    }
}

/// Validate an exact snapshot before committing. Instance keys here are opaque
/// (including UUIDs and legacy names). Public module IDs use valid_id instead.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn layout_valid(config: LayoutConfig, expected: Vec<String>) -> bool {
    let len = config.ordered_ids.len();
    if config.schema_version != LAYOUT_VERSION
        || len > MAX_LAYOUT_INSTANCES
        || len != expected.len()
    {
        return false;
    }
    let mut allowed: HashSet<_> = expected.iter().collect();
    if !config
        .ordered_ids
        .iter()
        .all(|id| !id.trim().is_empty() && allowed.remove(id))
    {
        return false;
    }
    allowed.extend(expected.iter());
    config.hidden_ids.iter().all(|id| allowed.remove(id))
}

/// Count hidden and unavailable instances. A repeatable module receives a new
/// instance key only after the user actually chooses to add it.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn layout_can_add(config: LayoutConfig, id: String, repeatable: bool) -> bool {
    config.schema_version == LAYOUT_VERSION
        && config.ordered_ids.len() < MAX_LAYOUT_INSTANCES
        && (repeatable || (!id.trim().is_empty() && !config.ordered_ids.contains(&id)))
}

#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LayoutChange {
    Hide,
    Show,
    Move,
    Add,
    Copy,
    Remove,
}

/// Edits use stable instance keys. Move reorders only editable positions, so
/// unavailable or filtered slots stay pinned. Copy requires a fresh target key.
/// The host creates fresh settings and grants separately after a successful edit.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn edit_layout(
    mut config: LayoutConfig,
    editable: Vec<String>,
    removable: Vec<String>,
    change: LayoutChange,
    id: String,
    target: String,
) -> LayoutConfig {
    if config.schema_version != LAYOUT_VERSION
        || (change != LayoutChange::Add
            && (!editable.contains(&id) || !config.ordered_ids.contains(&id)))
    {
        return config;
    }
    let order = &mut config.ordered_ids;
    let hidden = &mut config.hidden_ids;
    match change {
        LayoutChange::Hide if !hidden.contains(&id) => hidden.push(id),
        LayoutChange::Show if hidden.contains(&id) => hidden.retain(|slot| *slot != id),
        LayoutChange::Remove if removable.contains(&id) => {
            order.retain(|slot| *slot != id);
            hidden.retain(|slot| *slot != id);
        }
        LayoutChange::Add | LayoutChange::Copy => {
            if change == LayoutChange::Copy && (!removable.contains(&id) || hidden.contains(&id)) {
                return config;
            }
            let new = if change == LayoutChange::Copy {
                target
            } else {
                id
            };
            if order.len() < MAX_LAYOUT_INSTANCES && !new.trim().is_empty() && !order.contains(&new)
            {
                order.push(new);
            } else {
                return config;
            }
        }
        LayoutChange::Move if id != target && editable.contains(&target) => {
            let slots: HashSet<_> = editable.iter().collect();
            let mut selected: Vec<_> = order
                .iter()
                .filter(|key| slots.contains(key))
                .cloned()
                .collect();
            if let (Some(from), Some(to)) = (
                selected.iter().position(|key| *key == id),
                selected.iter().position(|key| *key == target),
            ) {
                let moving = selected.remove(from);
                selected.insert(to, moving);
                for (slot, key) in order
                    .iter_mut()
                    .filter(|k| slots.contains(*k))
                    .zip(selected)
                {
                    *slot = key;
                }
            } else {
                return config;
            }
        }
        _ => return config,
    }
    config.is_customized = true;
    config
}
