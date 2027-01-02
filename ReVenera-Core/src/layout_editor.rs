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

/// A package can remain installed without occupying a slot. Keep picker-only
/// entries separate from persisted instances, including unavailable copies.
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LayoutSlots {
    pub order: Vec<String>,
    pub hidden: Vec<String>,
    pub can_save: bool,
    pub available: Vec<String>,
    pub hidden_by_default: Vec<String>,
    pub copies: HashMap<String, String>,
    pub packages: Vec<String>,
    pub unplaced: Vec<String>,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LayoutChoices {
    pub visible_ids: Vec<String>,
    pub addable_ids: Vec<String>,
    pub duplicable_ids: Vec<String>,
    pub blocked_ids: Vec<String>,
    pub next_numbers: HashMap<String, i32>,
    pub placement: LayoutConfig,
}

/// The display number may be reused after deletion. A fresh UUID is required
/// for the instance itself, since the grant belongs to the full instance key.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn layout_copy_number(slot: String) -> Option<i32> {
    let (number, token) = slot.strip_prefix("@local.copy_")?.split_once('_')?;
    if number.starts_with('0')
        || !number.bytes().all(|b| b.is_ascii_digit())
        || token.len() != 32
        || !token
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
    {
        return None;
    }
    number
        .parse()
        .ok()
        .filter(|n| (2..=layout_limit()).contains(n))
}

impl LayoutSlots {
    fn placement(&self, defaults: &[String]) -> LayoutConfig {
        let placed = |ids: &[String]| {
            ids.iter()
                .filter(|id| !self.unplaced.contains(id))
                .cloned()
                .collect::<Vec<_>>()
        };
        let ordered_ids = placed(&self.order);
        let hidden_ids = placed(&self.hidden);
        LayoutConfig {
            schema_version: LAYOUT_VERSION,
            is_customized: ordered_ids != defaults || !hidden_ids.is_empty(),
            ordered_ids,
            hidden_ids,
        }
    }

    fn visible(&self) -> Vec<String> {
        self.order
            .iter()
            .filter(|id| self.available.contains(id) && !self.hidden.contains(id))
            .cloned()
            .collect()
    }

    fn next_number(&self, package: &str) -> Option<i32> {
        let used: HashSet<_> = self
            .copies
            .iter()
            .filter(|(_, owner)| *owner == package)
            .filter_map(|(slot, _)| layout_copy_number(slot.clone()))
            .collect();
        (2..=layout_limit()).find(|n| !used.contains(n))
    }
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn layout_choices(slots: LayoutSlots, defaults: Vec<String>) -> LayoutChoices {
    let placement = slots.placement(&defaults);
    let full = placement.ordered_ids.len() >= MAX_LAYOUT_INSTANCES;
    let visible_ids = slots.visible();
    let blocked_ids = if full { slots.unplaced.clone() } else { vec![] };
    let addable_ids = slots
        .order
        .iter()
        .filter(|id| {
            slots.available.contains(id) && slots.hidden.contains(id) && !blocked_ids.contains(id)
        })
        .cloned()
        .collect();
    let mut next_numbers = HashMap::new();
    let mut duplicable_ids = Vec::new();
    if !full && slots.can_save {
        for id in visible_ids.iter().filter(|id| slots.packages.contains(id)) {
            if let Some(number) = slots.next_number(id) {
                next_numbers.insert(id.clone(), number);
                duplicable_ids.push(id.clone());
            }
        }
    }
    LayoutChoices {
        visible_ids,
        addable_ids,
        duplicable_ids,
        blocked_ids,
        next_numbers,
        placement,
    }
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn edit_slots(
    mut slots: LayoutSlots,
    change: LayoutChange,
    id: String,
    target: String,
) -> LayoutSlots {
    if !slots.can_save || !slots.available.contains(&id) || change == LayoutChange::Add {
        return slots;
    }
    let mut config = slots.placement(&[]);
    if change == LayoutChange::Copy {
        // Picker entries must not consume the capacity needed for a real copy.
        let Some(number) = layout_copy_number(target.clone()) else {
            return slots;
        };
        if slots.next_number(&id) != Some(number) || slots.order.contains(&target) {
            return slots;
        }
        let result = edit_layout(
            config,
            slots.available.clone(),
            slots.packages.clone(),
            change,
            id.clone(),
            target.clone(),
        );
        if result.ordered_ids.contains(&target) {
            slots.order.push(target.clone());
            slots.available.push(target.clone());
            slots.copies.insert(target, id);
        }
        return slots;
    }
    if change == LayoutChange::Show
        && slots.unplaced.contains(&id)
        && config.ordered_ids.len() >= MAX_LAYOUT_INSTANCES
    {
        return slots;
    }
    let editable = if change == LayoutChange::Move {
        slots.visible()
    } else {
        slots.available.clone()
    };
    let removable = slots
        .copies
        .keys()
        .chain(slots.packages.iter())
        .cloned()
        .collect();
    config.ordered_ids = slots.order;
    config.hidden_ids = slots.hidden;
    let edited = edit_layout(config, editable, removable, change, id.clone(), target);
    slots.order = edited.ordered_ids;
    slots.hidden = edited.hidden_ids;
    if change == LayoutChange::Show {
        slots.unplaced.retain(|key| *key != id);
    } else if change == LayoutChange::Remove && !slots.order.contains(&id) {
        if slots.copies.remove(&id).is_some() {
            slots.available.retain(|key| *key != id);
            slots.hidden_by_default.retain(|key| *key != id);
        } else if slots.packages.contains(&id) {
            // The primary instance goes back to the picker. Its copies remain placed.
            slots.order.push(id.clone());
            slots.hidden.push(id.clone());
            if !slots.unplaced.contains(&id) {
                slots.unplaced.push(id);
            }
        }
    }
    slots
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn reset_slots(mut slots: LayoutSlots) -> LayoutSlots {
    if slots.can_save {
        slots.available.retain(|id| !slots.copies.contains_key(id));
        slots
            .hidden_by_default
            .retain(|id| !slots.copies.contains_key(id));
        slots.order.retain(|id| !slots.copies.contains_key(id));
        let mut defaults = slots.available.iter();
        for id in &mut slots.order {
            if slots.available.contains(id) {
                if let Some(replacement) = defaults.next() {
                    *id = replacement.clone();
                }
            }
        }
        slots.hidden = slots
            .order
            .iter()
            .filter(|id| !slots.available.contains(id) || slots.hidden_by_default.contains(id))
            .cloned()
            .collect();
        slots.copies.clear();
        slots.unplaced = slots.packages.clone();
    }
    slots
}

/// Explicitly forgetting a package also removes disabled and unavailable
/// instances. Ordinary uninstall never invokes this operation.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn forget_layout_package(
    mut config: LayoutConfig,
    copies: HashMap<String, String>,
    id: String,
    defaults: Vec<String>,
) -> LayoutConfig {
    if config.schema_version == LAYOUT_VERSION {
        let keep = |key: &String| *key != id && copies.get(key) != Some(&id);
        config.ordered_ids.retain(keep);
        config.hidden_ids.retain(keep);
        config.is_customized = config.ordered_ids != defaults || !config.hidden_ids.is_empty();
    }
    config
}
