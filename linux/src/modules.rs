use crate::i18n::tr;
use crate::library::Library;
use crate::sources::Source as Installed;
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
pub struct AdditionalSource {
    pub key: String,
    pub digest: String,
}

// Keep the external source grant separate from the old local-only field so
// an older client will never reinterpret it as access to the user's library.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Online {
    pub key: String,
    pub period: String,
    pub digest: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub extra: Vec<AdditionalSource>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub tags: Vec<String>,
    granted: bool,
}

impl Online {
    pub fn matches(&self, source: &Installed) -> bool {
        source.enabled && self.key == source.key && self.digest == source.script_digest
    }

    pub fn mixed(&self) -> bool {
        !self.extra.is_empty() || !self.tags.is_empty()
    }

    fn bindings(&self) -> impl Iterator<Item = (&str, &str)> {
        std::iter::once((self.key.as_str(), self.digest.as_str())).chain(
            self.extra
                .iter()
                .map(|s| (s.key.as_str(), s.digest.as_str())),
        )
    }

    fn valid(&self, daily: bool) -> bool {
        let mut selected = BTreeSet::new();
        self.extra.len() < 64
            && self.tags.len() <= 32
            && self
                .tags
                .iter()
                .all(|tag| tag.len() <= 4096 && !tag.trim().is_empty())
            && self.bindings().all(|(key, digest)| {
                !key.trim().is_empty()
                    && key != "local"
                    && selected.insert(key)
                    && digest.len() == 64
                    && digest.bytes().all(|b| b.is_ascii_hexdigit())
            })
            && if daily {
                // The first supported Discover channel need not have index zero.
                self.period.bytes().all(|b| b.is_ascii_digit())
            } else {
                !self.mixed() && !self.period.is_empty()
            }
    }

    pub fn sources<'a>(&self, installed: &'a [Installed]) -> Option<Vec<&'a Installed>> {
        self.bindings()
            .map(|(key, digest)| {
                installed
                    .iter()
                    .find(|s| s.enabled && s.key == key && s.script_digest == digest)
            })
            .collect()
    }
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Config {
    pub source: Source,
    pub view: View,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub online: Option<Online>,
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
            online: None,
            authorized: false,
            unread_only: false,
            limit: default_limit(),
            grant_epoch: 0,
        }
    }
}

impl Config {
    pub fn authorized(&self) -> bool {
        self.online.as_ref().map_or(self.authorized, |o| o.granted)
    }

    pub fn select_online(&mut self, source: &Installed, period: &str) {
        self.authorize(false);
        self.unread_only = false;
        self.online = Some(Online {
            key: source.key.clone(),
            period: period.into(),
            digest: source.script_digest.clone(),
            tags: vec![],
            extra: vec![],
            granted: false,
        });
    }

    pub fn set_period(&mut self, period: &str) {
        let Some(online) = self.online.as_mut() else {
            return;
        };
        if online.period != period {
            online.period = period.to_owned();
            self.authorize(false);
        }
    }

    pub fn set_extra(&mut self, key: &str, selected: Option<&Installed>) {
        let Some(online) = self.online.as_mut() else {
            return;
        };
        online.extra.retain(|s| s.key != key);
        if let Some(source) = selected {
            online.extra.push(AdditionalSource {
                key: key.to_owned(),
                digest: source.script_digest.clone(),
            });
        }
        self.authorize(false);
    }

    pub fn set_tags(&mut self, input: &str) {
        let Some(online) = self.online.as_mut() else {
            return;
        };
        let mut seen = BTreeSet::new();
        let tags: Vec<_> = input
            .split([',', '，', '\n'])
            .map(str::trim)
            .filter(|s| !s.is_empty() && seen.insert(*s))
            .map(str::to_owned)
            .collect();
        if online.tags != tags {
            online.tags = tags;
            self.authorize(false);
        }
    }

    pub fn authorize(&mut self, value: bool) {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        if self.authorized() != value {
            if let Some(online) = &mut self.online {
                online.granted = value;
            } else {
                self.authorized = value;
            }
            self.grant_epoch = NEXT.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub fn select(&mut self, source: Source) {
        if self.online.is_some() || self.source != source {
            self.authorize(false);
            self.online = None;
            self.source = source;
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

pub fn title(key: &str, online: bool) -> String {
    match key {
        SHORTCUTS => tr("快捷入口").into(),
        RECENT => tr("最近阅读").into(),
        DAILY => tr("每日推荐").into(),
        _ if online => tr_format!(
            "漫画源排行 {}",
            "漫畫來源排行 {}",
            "Source Ranking {}",
            key.trim_start_matches(RANK)
        ),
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
            && self.modules.iter().all(|(key, m)| {
                LIMITS.contains(&m.limit)
                    && m.online
                        .as_ref()
                        .is_none_or(|online| !m.authorized && online.valid(key == DAILY))
            })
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

    pub fn access(&self, key: &str, installed: &[Installed]) -> Option<ModuleAccess> {
        let config = self.modules.get(key)?;
        let mut actions = vec!["read".into(), "open-details".into()];
        let mut scope = config.source.scope();
        let mut revision = format!(
            "{}:{:?}:{}:{}",
            config.grant_epoch, config.view, config.limit, config.unread_only
        );
        let capability = if let Some(online) = &config.online {
            let origins = online.sources(installed)?;
            if key != DAILY
                && !(origins[0].granted && origins[0].periods().any(|(id, _)| id == online.period))
            {
                return None;
            }
            scope = &online.key;
            // Bind every selected script, account state, channel and tag. Their
            // order also affects which source contributes first.
            let accounts: Vec<_> = origins.iter().map(|s| (s.logged, &s.session_id)).collect();
            revision.push_str(&serde_json::to_string(&(online, accounts)).ok()?);
            actions.push("refresh".into());
            if key == DAILY {
                "online.daily"
            } else {
                actions.push("query-ranking".into());
                "online.ranking"
            }
        } else if key == DAILY {
            actions.push("refresh".into());
            "local.daily"
        } else {
            "local.ranking"
        };
        Some(ModuleAccess {
            instance: key.into(),
            revision,
            capability: capability.into(),
            scope: scope.into(),
            actions,
            enabled: !self.hidden.contains(key) && self.order.iter().any(|k| k == key),
            granted: config.authorized(),
        })
    }

    pub fn permits(
        &self,
        rendered: &ModuleAccess,
        action: &str,
        editing: bool,
        installed: &[Installed],
    ) -> bool {
        home_permits(
            rendered.clone(),
            self.access(&rendered.instance, installed),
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
        let access = layout.access(key, &[])?;
        // No book, reading history or favorite lookups before read authorization.
        if !layout.permits(&access, "read", false, &[]) {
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
        let first = layout.access(a, &[]).unwrap();
        let second = layout.access(b, &[]).unwrap();
        let daily = layout.access(DAILY, &[]).unwrap();
        assert!(layout.permits(&first, "open-details", false, &[]));
        assert!(!layout.permits(&first, "refresh", false, &[]));
        assert!(!layout.permits(&first, "open-details", true, &[]));
        assert!(layout.permits(&daily, "refresh", false, &[]));
        layout.modules.get_mut(a).unwrap().authorize(false);
        assert!(!layout.permits(&first, "open-details", false, &[]));
        assert!(layout.permits(&second, "open-details", false, &[]));
        layout.modules.get_mut(a).unwrap().authorize(true);
        assert!(!layout.permits(&first, "open-details", false, &[]));
        let restored = layout.access(a, &[]).unwrap();
        layout.remove(a);
        layout.add(false);
        layout.modules.get_mut(a).unwrap().authorize(true);
        assert!(!layout.permits(&restored, "open-details", false, &[]));
        layout.set_visible(DAILY, false);
        assert!(!layout.permits(&daily, "refresh", false, &[]));
        layout.set_visible(DAILY, true);
        layout
            .modules
            .get_mut(DAILY)
            .unwrap()
            .select(Source::Favorites);
        assert!(!layout.permits(&daily, "open-details", false, &[]));
        assert!(layout.permits(&second, "open-details", false, &[]));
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
        assert!(!lib
            .state
            .layout
            .permits(&first.access, "refresh", false, &[]));
        lib.state.layout.modules.get_mut(DAILY).unwrap().limit = 0;
        assert!(!lib.state.layout.valid());
    }

    fn source(key: &str) -> Installed {
        serde_json::from_value(serde_json::json!({
            "key":key,"name":"云帆","version":"1","url":"","enabled":true,
            "granted":false,"logged":false,"login":false,"cookies":[],"website":"",
            "register":"","ranking":["day-日榜","week-周榜"],"search":true,"builtin":"",
            "origins":[],"scriptDigest":"b".repeat(64)
        }))
        .unwrap()
    }

    #[test]
    fn per_source_actions_require_current_script_and_two_distinct_grants() {
        let mut sources = [source("f5_a")];
        let mut layout = Layout::default();
        let rank = "local.ranking.1";
        for key in [rank, DAILY] {
            layout.add(key == DAILY);
            let module = layout.modules.get_mut(key).unwrap();
            module.authorize(true);
            module.select_online(&sources[0], if key == DAILY { "" } else { "day" });
            assert!(!module.authorized());
            module.authorize(true);
            assert!(!module.authorized); // downgrade cannot silently access local books
            assert!(layout.access(key, &[]).is_none());
        }
        assert!(layout.valid());
        let daily = layout.access(DAILY, &sources).unwrap();
        assert!(layout.permits(&daily, "refresh", false, &sources));
        assert!(layout.access(rank, &sources).is_none());
        sources[0].granted = true;
        let old = layout.access(rank, &sources).unwrap();
        assert!(layout.permits(&old, "query-ranking", false, &sources));
        sources[0].granted = false;
        assert!(!layout.permits(&old, "open-details", false, &sources));
        sources[0].granted = true;
        let m = layout.modules.get_mut(rank).unwrap();
        m.set_period("week");
        assert!(!m.authorized());
        m.authorize(true);
        assert!(!layout.permits(&old, "open-details", false, &sources));
        assert!(layout.permits(&daily, "open-details", false, &sources));
        let week = layout.access(rank, &sources).unwrap();
        let module = layout.modules.get_mut(DAILY).unwrap();
        module.set_period("2");
        assert!(!module.authorized());
        module.authorize(true);
        assert!(layout.valid());
        assert!(!layout.permits(&daily, "open-details", false, &sources));
        assert!(layout.permits(&week, "query-ranking", false, &sources));
        let daily = layout.access(DAILY, &sources).unwrap();
        assert!(layout.permits(&daily, "open-details", false, &sources));
        sources[0].logged = true;
        assert!(!layout.permits(&daily, "open-details", false, &sources));
        sources[0].script_digest = "c".repeat(64);
        assert!(layout.access(DAILY, &sources).is_none());
        assert!(layout.access(rank, &sources).is_none());
    }

    #[test]
    fn mixed_daily_rechecks_every_script_account_and_filter() {
        let mut sources = [source("A"), source("B"), source("C")];
        let mut layout = Layout::default();
        layout.add(true);
        let module = layout.modules.get_mut(DAILY).unwrap();
        module.select_online(&sources[0], "2");
        module.authorize(true);
        module.set_extra("B", Some(&sources[1]));
        assert!(!module.authorized());
        module.authorize(true);
        let mixed = layout.access(DAILY, &sources).unwrap();
        assert!(!layout.permits(&mixed, "read", false, &sources[..1]));
        sources[2].enabled = false;
        assert!(layout.permits(&mixed, "open-details", false, &sources));
        sources[1].logged = true;
        assert!(!layout.permits(&mixed, "open-details", false, &sources));
        let first_account = layout.access(DAILY, &sources).unwrap();
        sources[1].session_id = "second".into();
        assert!(!layout.permits(&first_account, "refresh", false, &sources));
        let current = layout.access(DAILY, &sources).unwrap();
        let module = layout.modules.get_mut(DAILY).unwrap();
        module.set_tags("风， 风, 海");
        assert!(!module.authorized());
        module.authorize(true);
        module.set_tags("风, 海");
        assert!(module.authorized());
        let selected = module.online.as_ref().unwrap();
        assert_eq!(selected.tags, ["风", "海"]);
        assert_eq!(selected.period, "2");
        assert_eq!(selected.extra[0].key, "B");
        assert!(!layout.permits(&current, "refresh", false, &sources));
        let tagged = layout.access(DAILY, &sources).unwrap();
        sources[1].script_digest = "c".repeat(64);
        assert!(!layout.permits(&tagged, "open-details", false, &sources));
        let module = layout.modules.get_mut(DAILY).unwrap();
        module.set_extra("B", None);
        assert!(!module.authorized());
        assert!(module.online.as_ref().unwrap().mixed());
        module.set_tags("");
        assert!(!module.online.as_ref().unwrap().mixed());
        assert!(layout.valid());
    }

    #[test]
    fn daily_options_enforce_origin_tag_and_byte_limits() {
        let mut config = Config::default();
        config.select_online(&source("primary"), "");
        for i in 1..64 {
            let name = format!("extra{i}");
            config.set_extra(&name, Some(&source(&name)));
        }
        let tags = (1..=32)
            .map(|i| i.to_string())
            .collect::<Vec<_>>()
            .join(",");
        config.set_tags(&tags);
        assert!(config.online.as_ref().unwrap().valid(true));
        config.set_tags(&format!("{tags},33"));
        assert!(!config.online.as_ref().unwrap().valid(true));
        config.set_tags(&"海".repeat(1366));
        assert!(!config.online.as_ref().unwrap().valid(true));
        config.set_tags("");
        config.set_extra("extra64", Some(&source("extra64")));
        assert!(!config.online.as_ref().unwrap().valid(true));
        config.set_extra("extra64", None);
        assert!(config.online.as_ref().unwrap().valid(true));
        config.set_extra("primary", Some(&source("primary")));
        assert!(!config.online.as_ref().unwrap().valid(true));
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
        assert_eq!(layout.order.len(), MAX_INSTANCES);
        assert!(layout.valid());
        assert!(!layout.modules.contains_key(DAILY));
        layout.remove("local.ranking.3");
        layout.add(true);
        assert_eq!(layout.order.len(), MAX_INSTANCES);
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
