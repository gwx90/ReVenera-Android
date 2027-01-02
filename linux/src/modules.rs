use crate::i18n::tr;
use crate::library::Library;
use revenera_core::{
    edit_layout, home_local, home_permits, layout_can_add, layout_valid, resolve_layout, HomeBook,
    LayoutChange, LayoutConfig, LayoutEntry, ModuleAccess, MAX_LAYOUT_INSTANCES as MAX_INSTANCES,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::{AtomicU64, Ordering};

pub const SHORTCUTS: &str = "local.shortcuts";
pub const RECENT: &str = "local.recent";
pub const DAILY: &str = "local.daily";
const RANK: &str = "local.ranking.";
pub const LIMITS: [u8; 5] = [1, 3, 6, 9, 10];
const fn default_limit() -> u8 {
    10
}

#[derive(Clone, Copy, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
pub enum Source {
    #[default]
    Library,
    Favorites,
    History,
}

impl Source {
    pub const ALL: [Self; 3] = [Self::Library, Self::Favorites, Self::History];
    fn scope(self) -> &'static str {
        match self {
            Self::Library => "library",
            Self::Favorites => "favorites",
            Self::History => "history",
        }
    }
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

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Config {
    pub source: Source,
    pub view: View,
    authorized: bool,
    pub unread_only: bool,
    #[serde(default = "default_limit")]
    pub limit: u8,
    // A recycled display number must never revive an old GTK callback. Only
    // the instance whose grant changed gets a new, process-local generation.
    #[serde(skip)]
    grant_epoch: u64,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            source: Source::Library,
            view: View::List,
            authorized: false,
            unread_only: false,
            limit: default_limit(),
            grant_epoch: 0,
        }
    }
}

impl Config {
    pub fn authorized(&self) -> bool {
        self.authorized
    }

    pub fn authorize(&mut self, value: bool) {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        if self.authorized != value {
            self.authorized = value;
            self.grant_epoch = NEXT.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub fn select(&mut self, source: Source) {
        if self.source != source {
            self.source = source;
            self.authorize(false);
            if source == Source::History {
                self.unread_only = false;
            }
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
            && self.modules.values().all(|m| LIMITS.contains(&m.limit))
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

    fn access(&self, key: &str) -> Option<ModuleAccess> {
        let config = self.modules.get(key)?;
        let mut actions = vec!["read".into(), "open-details".into()];
        let capability = if key == DAILY {
            actions.push("refresh".into());
            "local.daily"
        } else {
            "local.ranking"
        };
        Some(ModuleAccess {
            instance: key.into(),
            revision: format!(
                "{}:{:?}:{}:{}",
                config.grant_epoch, config.view, config.limit, config.unread_only
            ),
            capability: capability.into(),
            scope: config.source.scope().into(),
            actions,
            enabled: !self.hidden.contains(key) && self.order.iter().any(|k| k == key),
            granted: config.authorized(),
        })
    }

    pub fn permits(&self, rendered: &ModuleAccess, action: &str, editing: bool) -> bool {
        home_permits(
            rendered.clone(),
            self.access(&rendered.instance),
            editing,
            action.into(),
            false,
        )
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

pub struct Suggestions {
    pub access: ModuleAccess,
    pub books: Vec<String>,
    pub more: bool,
}

impl Library {
    pub fn suggestions(&self, key: &str, day: i32, batch: i32) -> Option<Suggestions> {
        let layout = &self.state.layout;
        let access = layout.access(key)?;
        // No book, reading history or favorite lookups before read authorization.
        if !layout.permits(&access, "read", false) {
            return None;
        }
        let config = &layout.modules[key];
        let history = if config.source == Source::History {
            self.history().into_iter().collect::<BTreeSet<_>>()
        } else {
            BTreeSet::new()
        };
        let candidates = self
            .books
            .iter()
            .map(|id| HomeBook {
                source: "local".into(),
                id: id.clone(),
                favorite: config.source == Source::Favorites && self.state.favorites.contains(id),
                history: history.contains(id),
                read: config.unread_only && self.state.pages.contains_key(id),
                opens: if key == DAILY {
                    0
                } else {
                    self.opens(id).try_into().unwrap_or(i64::MAX)
                },
            })
            .collect();
        let selection = home_local(
            candidates,
            access.scope.clone(),
            key == DAILY && config.unread_only,
            key != DAILY,
            day,
            0,
            config.limit.into(),
            batch,
        );
        let books = selection
            .indices
            .into_iter()
            .map(|i| self.books[i as usize].clone())
            .collect();
        Some(Suggestions {
            access,
            books,
            more: key == DAILY && selection.total > config.limit.into(),
        })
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
            daily.authorize(true);
            let first = s.layout.modules.get_mut(a).unwrap();
            first.select(Source::Favorites);
            first.authorize(true);
            let second = s.layout.modules.get_mut(b).unwrap();
            second.select(Source::History);
            second.authorize(true);
            second.view = View::Grid;
        })
        .unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        assert_eq!(lib.state.layout.visible(), [SHORTCUTS, RECENT, DAILY, a, b]);
        assert_eq!(lib.suggestions(a, 0, 0).unwrap().books, ["长篇.pdf"]);
        assert_eq!(
            lib.suggestions(b, 0, 0).unwrap().books,
            ["短篇.cbz", "长篇.pdf"]
        );
        assert_eq!(lib.suggestions(DAILY, 0, 0).unwrap().books, ["未读.7z"]);
        lib.save(|s| {
            s.layout.modules.get_mut(a).unwrap().select(Source::Library);
            s.layout.hidden.insert(DAILY.into());
        })
        .unwrap();
        assert!(lib.suggestions(a, 0, 0).is_none());
        assert!(lib.suggestions(DAILY, 0, 0).is_none());
        assert_eq!(lib.suggestions(b, 0, 0).unwrap().books.len(), 2);
        lib.save(|s| {
            s.layout.remove(a);
            s.layout.remove(DAILY);
            s.layout.add(false);
        })
        .unwrap();
        assert!(lib.suggestions(a, 0, 0).is_none());
        assert_eq!(lib.state.layout.modules[b].view, View::Grid);
        assert_eq!(lib.state.layout.visible(), [SHORTCUTS, RECENT, b, a]);
    }

    #[test]
    fn rendered_actions_follow_instance_not_slot_number_or_global_revision() {
        let mut layout = Layout::default();
        let a = "local.ranking.1";
        let b = "local.ranking.2";
        for key in [a, b, DAILY] {
            layout.add(key == DAILY);
            layout.modules.get_mut(key).unwrap().authorize(true);
        }
        let first = layout.access(a).unwrap();
        let second = layout.access(b).unwrap();
        let daily = layout.access(DAILY).unwrap();
        assert!(layout.permits(&first, "open-details", false));
        assert!(!layout.permits(&first, "refresh", false));
        assert!(!layout.permits(&first, "open-details", true));
        assert!(layout.permits(&daily, "refresh", false));
        layout.modules.get_mut(a).unwrap().authorize(false);
        assert!(!layout.permits(&first, "open-details", false));
        assert!(layout.permits(&second, "open-details", false));
        layout.modules.get_mut(a).unwrap().authorize(true);
        assert!(!layout.permits(&first, "open-details", false));
        let restored = layout.access(a).unwrap();
        layout.remove(a);
        layout.add(false);
        layout.modules.get_mut(a).unwrap().authorize(true);
        assert!(!layout.permits(&restored, "open-details", false));
        layout.set_visible(DAILY, false);
        assert!(!layout.permits(&daily, "refresh", false));
        layout.set_visible(DAILY, true);
        layout
            .modules
            .get_mut(DAILY)
            .unwrap()
            .select(Source::Favorites);
        assert!(!layout.permits(&daily, "open-details", false));
        assert!(layout.permits(&second, "open-details", false));
    }

    #[test]
    fn daily_rollover_batches_and_tied_rankings_use_shared_file_identity() {
        let dir = tempfile::tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        lib.books = ["d.pdf", "a.pdf", "c.pdf", "b.pdf"]
            .map(String::from)
            .into();
        let layout = &mut lib.state.layout;
        let rank = "local.ranking.1";
        layout.add(true);
        layout.add(false);
        let old: Config = serde_json::from_str(
            r#"{"source":"Library","view":"List","authorized":true,"unread_only":false}"#,
        )
        .unwrap();
        assert_eq!(old.limit, 10);
        layout.modules.insert(rank.into(), old);
        let daily = layout.modules.get_mut(DAILY).unwrap();
        daily.authorize(true);
        daily.limit = 3;
        let first = lib.suggestions(DAILY, 20001, 0).unwrap();
        assert_eq!(first.books, ["b.pdf", "c.pdf", "d.pdf"]);
        assert!(first.more);
        assert_eq!(
            lib.suggestions(DAILY, 20001, 1).unwrap().books,
            ["a.pdf", "b.pdf", "c.pdf"]
        );
        assert_eq!(
            lib.suggestions(DAILY, 20002, 0).unwrap().books,
            ["c.pdf", "d.pdf", "a.pdf"]
        );
        assert_eq!(
            lib.suggestions(rank, 20002, 1).unwrap().books,
            ["a.pdf", "b.pdf", "c.pdf", "d.pdf"]
        );
        lib.state.layout.modules.get_mut(DAILY).unwrap().limit = 10;
        assert!(!lib.suggestions(DAILY, 20001, 0).unwrap().more);
        assert!(!lib.state.layout.permits(&first.access, "refresh", false));
        lib.state.layout.modules.get_mut(DAILY).unwrap().limit = 0;
        assert!(!lib.state.layout.valid());
    }

    #[test]
    fn native_edits_preserve_grants_and_never_remove_built_ins() {
        let mut layout = Layout::default();
        layout.add(false);
        let id = "local.ranking.1";
        layout.modules.get_mut(id).unwrap().authorize(true);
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
