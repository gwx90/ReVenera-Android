use crate::i18n::tr;
use crate::library::Library;
use revenera_core::{
    edit_layout, layout_can_add, layout_valid, resolve_layout, LayoutChange, LayoutConfig,
    LayoutEntry, MAX_LAYOUT_INSTANCES as MAX_INSTANCES,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const SHORTCUTS: &str = "local.shortcuts";
pub const RECENT: &str = "local.recent";
pub const DAILY: &str = "local.daily";
const RANK: &str = "local.ranking.";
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
    fn snapshot(&self) -> LayoutConfig {
        LayoutConfig {
            schema_version: 1,
            ordered_ids: self.order.clone(),
            hidden_ids: self.hidden.iter().cloned().collect(),
            is_customized: true,
        }
    }

    pub fn valid(&self) -> bool {
        let expected = [SHORTCUTS.to_string(), RECENT.to_string()]
            .into_iter()
            .chain(self.modules.keys().cloned())
            .collect();
        layout_valid(self.snapshot(), expected)
            && self.modules.keys().all(|id| {
                id == DAILY
                    || id
                        .strip_prefix(RANK)
                        .and_then(|n| n.parse::<usize>().ok())
                        .is_some_and(|n| {
                            (1..=MAX_INSTANCES).contains(&n) && *id == format!("{RANK}{n}")
                        })
            })
    }

    fn edit(&mut self, action: LayoutChange, id: &str, target: &str) {
        let result = edit_layout(
            self.snapshot(),
            self.order.clone(),
            self.modules.keys().cloned().collect(),
            action,
            id.into(),
            target.into(),
        );
        self.order = result.ordered_ids;
        self.hidden = result.hidden_ids.into_iter().collect();
    }

    pub fn set_visible(&mut self, key: &str, visible: bool) {
        self.edit(
            if visible {
                LayoutChange::Show
            } else {
                LayoutChange::Hide
            },
            key,
            "",
        );
    }

    pub fn move_to(&mut self, from: usize, to: usize) {
        if let (Some(key), Some(target)) = (self.order.get(from), self.order.get(to)) {
            self.edit(LayoutChange::Move, &key.clone(), &target.clone());
        }
    }

    pub fn can_add(&self, daily: bool) -> bool {
        layout_can_add(self.snapshot(), DAILY.into(), !daily)
    }

    pub fn add(&mut self, daily: bool) {
        if !self.can_add(daily) {
            return;
        }
        let key = if daily {
            DAILY.into()
        } else {
            (1..)
                .map(|n| format!("{RANK}{n}"))
                .find(|id| !self.modules.contains_key(id))
                .unwrap()
        };
        self.edit(LayoutChange::Add, &key, "");
        if self.order.contains(&key) {
            self.modules.insert(
                key,
                Config {
                    view: if daily { View::Carousel } else { View::List },
                    ..Config::default()
                },
            );
        }
    }

    pub fn remove(&mut self, key: &str) {
        self.edit(LayoutChange::Remove, key, "");
        if !self.order.iter().any(|id| id == key) {
            self.modules.remove(key);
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
        resolve_layout(entries, Some(self.snapshot()))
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
    fn native_edits_preserve_grants_and_never_remove_built_ins() {
        let mut layout = Layout::default();
        layout.add(false);
        let id = "local.ranking.1";
        layout.modules.get_mut(id).unwrap().authorized = true;
        layout.move_to(2, 0);
        layout.set_visible(id, false);
        layout.remove(RECENT);
        assert_eq!(layout.visible(), [SHORTCUTS, RECENT]);
        layout.set_visible(id, true);
        assert_eq!(layout.visible(), [id, SHORTCUTS, RECENT]);
        assert!(layout.valid() && layout.modules[id].authorized);
        layout.order.push(id.into());
        assert!(!layout.valid());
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
