//! Layout and content rules operate on snapshots. Optional features read
//! host-selected books or run a source with host-provided I/O.
mod backup;
mod library;
pub use backup::{backup_plan, BackupError, BackupPlan};
mod archive;
pub use archive::*;
mod backup_match;
pub use backup_match::*;
#[cfg(feature = "comics")]
mod comics;
#[cfg(feature = "comics")]
pub use comics::{comic_from_folder, comic_index, comic_page, ComicError};
mod daily;
pub use daily::*;
mod downloads;
pub use downloads::*;
mod favorites;
pub use favorites::*;
mod home;
pub use home::*;
mod legacy;
pub use legacy::*;
mod layout_editor;
pub use layout_editor::*;
mod package;
pub use package::*;
mod history;
pub use history::*;
mod reader;
pub use reader::*;
mod tags;
pub use tags::*;
mod source_forms;
pub use source_forms::*;
mod source_input;
pub use source_input::*;
mod source_content;
pub use source_content::*;
mod source_catalog;
pub use source_catalog::*;
mod source_browse;
pub use source_browse::*;
mod source_media;
pub use source_media::*;
mod source_host;
pub use source_host::*;
mod sync;
pub use sync::*;
mod rules;
pub use rules::*;
use std::collections::HashSet;

#[cfg(feature = "ffi")]
uniffi::setup_scaffolding!();

const LAYOUT_VERSION: i32 = 1;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LayoutEntry {
    pub id: String,
    pub hidden_by_default: bool,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LayoutConfig {
    pub schema_version: i32,
    pub ordered_ids: Vec<String>,
    pub hidden_ids: Vec<String>,
    pub is_customized: bool,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, PartialEq)]
pub struct ResolvedLayout {
    pub order: Vec<String>,
    pub hidden: Vec<String>,
    pub visible_ids: Vec<String>,
    pub addable_ids: Vec<String>,
    pub can_save: bool,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Error))]
#[derive(Debug, thiserror::Error)]
pub enum LayoutError {
    #[error("invalid module id {id} at index {index}")]
    InvalidId { index: i32, id: String },
    #[error("duplicate module id {id} at index {index}")]
    DuplicateId { index: i32, id: String },
}

// Preserve the Android v1 ID grammar, including mixed case and leading digits.
pub fn valid_id(id: &str) -> bool {
    id.contains('.')
        && id.split('.').all(|part| {
            !part.is_empty()
                && part
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
        })
}

/// Bad catalog entries are programming errors. Unknown but valid saved slots survive uninstall.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn resolve_layout(
    entries: Vec<LayoutEntry>,
    config: Option<LayoutConfig>,
) -> Result<ResolvedLayout, LayoutError> {
    let mut available = HashSet::new();
    for (index, entry) in entries.iter().enumerate() {
        let index = index as i32;
        if !valid_id(&entry.id) {
            return Err(LayoutError::InvalidId {
                index,
                id: entry.id.clone(),
            });
        }
        if !available.insert(&entry.id) {
            return Err(LayoutError::DuplicateId {
                index,
                id: entry.id.clone(),
            });
        }
    }

    let can_save = config
        .as_ref()
        .is_none_or(|saved| saved.schema_version <= LAYOUT_VERSION);
    let mut order = Vec::new();
    let mut hidden = Vec::new();
    let mut seen = HashSet::new();
    let mut hidden_ids = HashSet::new();
    if let Some(saved) = config
        .as_ref()
        .filter(|s| s.schema_version == LAYOUT_VERSION && s.is_customized)
    {
        for id in saved.ordered_ids.iter().chain(&saved.hidden_ids) {
            if valid_id(id) && seen.insert(id) {
                order.push(id.clone());
            }
        }
        for id in &saved.hidden_ids {
            if seen.contains(id) && hidden_ids.insert(id) {
                hidden.push(id.clone());
            }
        }
    }
    let defaults = order.is_empty();
    for entry in &entries {
        if !seen.contains(&entry.id) {
            order.push(entry.id.clone());
            if !defaults || entry.hidden_by_default {
                hidden_ids.insert(&entry.id);
                hidden.push(entry.id.clone());
            }
        }
    }
    let (addable_ids, visible_ids) = order
        .iter()
        .filter(|id| available.contains(id))
        .cloned()
        .partition(|id| hidden_ids.contains(id));
    Ok(ResolvedLayout {
        order,
        hidden,
        visible_ids,
        addable_ids,
        can_save,
    })
}

#[cfg(feature = "sources")]
mod sources;
#[cfg(feature = "sources")]
pub use sources::{SourceCancellation, SourceError, SourceSession, SourceTransport};

#[cfg(feature = "shelf")]
mod shelf;
#[cfg(feature = "shelf")]
pub use shelf::{
    SourceHttpRequest, SourceHttpResponse, SourceNetwork, SourceRegistryStore, SourceShelf,
};
