//! Book and episode identities shared by stored entries and portable copies.
use serde::{Deserialize, Serialize};
#[derive(Clone, Serialize, Deserialize)]
pub(crate) struct Book {
    pub(crate) key: String,
    pub(crate) id: String,
    pub(crate) title: String,
    #[serde(default)]
    pub(crate) subtitle: String,
    #[serde(default)]
    pub(crate) tags: Vec<String>,
    #[serde(default = "yes")]
    pub(crate) details: bool,
}
fn yes() -> bool {
    true
}

impl Book {
    pub(crate) fn validate(&self) -> Result<(), &'static str> {
        if [&self.key, &self.id, &self.title]
            .iter()
            .any(|s| s.trim().is_empty() || s.len() > 8192 || s.contains('\0'))
            || self.subtitle.len() > 8192
            || self.subtitle.contains('\0')
            || self.tags.len() > 256
            || self.tags.iter().any(|s| s.len() > 1024)
        {
            return Err("invalid_arguments");
        }
        Ok(())
    }
}
#[derive(Clone, Serialize, Deserialize)]
pub(crate) struct Chapter {
    pub(crate) id: String,
    #[serde(default)]
    pub(crate) group: String,
    #[serde(default)]
    pub(crate) title: String,
}
impl Chapter {
    #[cfg(feature = "shelf")]
    pub(crate) fn same(&self, other: &Self) -> bool {
        self.id == other.id && self.group == other.group
    }
    pub(crate) fn valid(&self) -> bool {
        [&self.id, &self.group, &self.title]
            .iter()
            .all(|s| s.len() <= 8192 && !s.contains('\0'))
    }
}
