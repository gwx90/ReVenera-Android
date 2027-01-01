use crate::i18n::tr;
use crate::library::Library;
use revenera_core::{resolve_layout, LayoutConfig, LayoutEntry};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const SHORTCUTS: &str = "local.shortcuts";
pub const RECENT: &str = "local.recent";
pub const DAILY: &str = "local.daily";
const RANK: &str = "local.ranking.";
// Same limit as Android HomeLayoutConfig, including the two built-ins.
pub const MAX_INSTANCES: usize = 128;

#[derive(Clone, Copy, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
pub enum Source {
    #[default]
    Library,
    Favorites,
    History,
}

impl Source {
    pub const ALL: [Self; 3] = [Self::Library, Self::Favorites, Self::History];
    pub fn title(self) -> &'static str {
        match self {
            Self::Library => tr("本地书库"),
            Self::Favorites => tr("收藏"),
            Self::History => tr("阅读历史"),
        }
    }
}

#[derive(Clone, Copy, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
pub enum View {
    #[default]
    List,
    Grid,
    Carousel,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct Config {
    pub source: Source,
    pub view: View,
    pub authorized: bool,
    pub unread_only: bool,
}

impl Config {
    pub fn select(&mut self, source: Source) {
        if self.source != source {
            self.source = source;
            self.authorized = false;
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Layout {
    pub order: Vec<String>,
    pub hidden: BTreeSet<String>,
    #[serde(default)]
    pub modules: BTreeMap<String, Config>,
}

impl Default for Layout {
    fn default() -> Self {
        Self {
            order: vec![SHORTCUTS.into(), RECENT.into()],
            hidden: BTreeSet::new(),
            modules: BTreeMap::new(),
        }
    }
}

pub fn title(key: &str) -> String {
    match key {
        SHORTCUTS => tr("快捷入口").into(),
        RECENT => tr("最近阅读").into(),
        DAILY => tr("每日推荐").into(),
        _ => tr_format!(
            "本地阅读榜 {}",
            "本機閱讀榜 {}",
            "Local Ranking {}",
            key.trim_start_matches(RANK)
        ),
    }
}

impl Layout {
    pub fn valid(&self) -> bool {
        let unique: BTreeSet<&String> = self.order.iter().collect();
        self.order.len() <= MAX_INSTANCES
            && unique.len() == self.order.len()
            && unique.len() == self.modules.len() + 2
            && self.order.iter().any(|id| id == SHORTCUTS)
            && self.order.iter().any(|id| id == RECENT)
            && self.hidden.iter().all(|id| unique.contains(id))
            && self.modules.keys().all(|id| {
                unique.contains(id)
                    && (id == DAILY
                        || id
                            .strip_prefix(RANK)
                            .and_then(|n| n.parse::<usize>().ok())
                            .is_some_and(|n| {
                                (1..=MAX_INSTANCES).contains(&n) && *id == format!("{RANK}{n}")
                            }))
            })
    }

    pub fn add(&mut self, daily: bool) {
        if self.order.len() >= MAX_INSTANCES {
            return;
        }
        let key = if daily {
            if self.modules.contains_key(DAILY) {
                return;
            }
            DAILY.into()
        } else {
            (1..)
                .map(|n| format!("{RANK}{n}"))
                .find(|id| !self.modules.contains_key(id))
                .unwrap()
        };
        self.modules.insert(
            key.clone(),
            Config {
                view: if daily { View::Carousel } else { View::List },
                ..Config::default()
            },
        );
        self.order.push(key);
    }

    pub fn remove(&mut self, key: &str) {
        if self.modules.remove(key).is_some() {
            self.order.retain(|id| id != key);
            self.hidden.remove(key);
        }
    }

    pub fn visible(&self) -> Vec<String> {
        let entries = self
            .order
            .iter()
            .cloned()
            .map(|id| LayoutEntry {
                id,
                hidden_by_default: false,
            })
            .collect();
        let saved = LayoutConfig {
            schema_version: 1,
            ordered_ids: self.order.clone(),
            hidden_ids: self.hidden.iter().cloned().collect(),
            is_customized: true,
        };
        resolve_layout(entries, Some(saved))
            .expect("validated module IDs")
            .visible_ids
    }
}

impl Library {
    // Apply the grant before enumerating any books. Each module reads only its
    // selected collection. Page turns never count as additional opens.
    pub fn suggestions(&self, key: &str, day: usize) -> Option<Vec<String>> {
        let config = self
            .state
            .layout
            .modules
            .get(key)
            .filter(|c| c.authorized && !self.state.layout.hidden.contains(key))?;
        let mut books = match config.source {
            Source::Library => self.books.clone(),
            Source::Favorites => self
                .books
                .iter()
                .filter(|b| self.state.favorites.contains(*b))
                .cloned()
                .collect(),
            Source::History => self.history(),
        };
        if key == DAILY {
            if config.unread_only {
                books.retain(|b| !self.state.pages.contains_key(b));
            }
            books.sort();
            if !books.is_empty() {
                let start = day % books.len();
                books.rotate_left(start);
            }
        } else {
            books.sort_by_key(|book| std::cmp::Reverse(self.opens(book)));
        }
        books.truncate(4);
        Some(books)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::Position;
    use std::fs;

    #[test]
    fn independent_sources_views_and_revocation_survive_restart() {
        let dir = tempfile::tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        for name in ["短篇.cbz", "长篇.pdf", "未读.7z"] {
            fs::write(lib.path(name), []).unwrap();
        }
        for (name, page, total) in [("短篇.cbz", 1, 2), ("长篇.pdf", 3, 10)] {
            lib.record(
                name,
                Position {
                    page,
                    total,
                    ..Position::default()
                },
                true,
            )
            .unwrap();
        }
        let short = lib.state.pages["短篇.cbz"].clone();
        lib.record("短篇.cbz", short.clone(), true).unwrap();
        lib.record("短篇.cbz", short, false).unwrap();
        assert_eq!(lib.opens("短篇.cbz"), 2);
        lib.toggle("长篇.pdf").unwrap();
        let a = "local.ranking.1";
        let b = "local.ranking.2";
        lib.save(|s| {
            s.layout.add(true);
            s.layout.add(false);
            s.layout.add(false);
            s.layout.add(true);
            let daily = s.layout.modules.get_mut(DAILY).unwrap();
            daily.unread_only = true;
            daily.authorized = true;
            let first = s.layout.modules.get_mut(a).unwrap();
            first.select(Source::Favorites);
            first.authorized = true;
            let second = s.layout.modules.get_mut(b).unwrap();
            second.select(Source::History);
            second.authorized = true;
            second.view = View::Grid;
        })
        .unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        assert_eq!(lib.state.layout.visible(), [SHORTCUTS, RECENT, DAILY, a, b]);
        assert_eq!(lib.suggestions(a, 0).unwrap(), ["长篇.pdf"]);
        assert_eq!(lib.suggestions(b, 0).unwrap(), ["短篇.cbz", "长篇.pdf"]);
        assert_eq!(lib.suggestions(DAILY, 0).unwrap(), ["未读.7z"]);
        lib.save(|s| {
            s.layout.modules.get_mut(a).unwrap().select(Source::Library);
            s.layout.hidden.insert(DAILY.into());
        })
        .unwrap();
        assert!(lib.suggestions(a, 0).is_none());
        assert!(lib.suggestions(DAILY, 0).is_none());
        assert_eq!(lib.suggestions(b, 0).unwrap().len(), 2);
        lib.save(|s| {
            s.layout.remove(a);
            s.layout.remove(DAILY);
            s.layout.add(false);
        })
        .unwrap();
        assert!(lib.suggestions(a, 0).is_none());
        assert_eq!(lib.state.layout.modules[b].view, View::Grid);
        assert_eq!(lib.state.layout.visible(), [SHORTCUTS, RECENT, b, a]);
    }

    #[test]
    fn limit_counts_hidden_and_built_in_instances() {
        let mut layout = Layout::default();
        layout.hidden.insert(SHORTCUTS.into());
        for _ in 0..MAX_INSTANCES {
            layout.add(false);
        }
        layout.add(true);
        assert_eq!(layout.order.len(), 128);
        assert!(layout.valid());
        assert!(!layout.modules.contains_key(DAILY));
        layout.remove("local.ranking.3");
        layout.add(true);
        assert_eq!(layout.order.len(), 128);
        assert!(layout.modules.contains_key(DAILY));
        layout
            .modules
            .insert("local.ranking.3".into(), Config::default());
        layout.order.push("local.ranking.3".into());
        assert!(!layout.valid());
    }

    #[test]
    fn reject_duplicate_or_unbound_module_ids() {
        let mut layout = Layout::default();
        layout.order.push(SHORTCUTS.into());
        assert!(!layout.valid());
        layout.order.pop();
        layout.order.push("other.id".into());
        layout.modules.insert("other.id".into(), Config::default());
        assert!(!layout.valid());
        layout.modules.clear();
        assert!(!layout.valid());
    }
}
