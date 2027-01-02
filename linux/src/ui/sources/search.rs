use super::*;

pub(super) enum TagAction<'a> {
    Search,
    Details(&'a Detail),
    Suggestions(&'a [String]),
}

impl Ui {
    fn scope(&self) -> Scope {
        self.view_state()
            .borrow()
            .scope
            .clone()
            .unwrap_or_else(|| self.library.borrow().state.online.scope.clone())
    }
    pub(in crate::ui) fn reset_query(&self) {
        let view = self.view_state();
        let mut view = view.borrow_mut();
        view.submitted = false;
        for feed in view.feeds.values_mut() {
            feed.reset();
        }
    }
    fn remember_query(&self, term: &str) {
        if self.library.borrow().state.profile.private_reading
            || revenera_core::source_is_link(term.into())
        {
            return;
        }
        if let Err(msg) = self.library.borrow_mut().save(|s| s.online.remember(term)) {
            self.toast(msg);
        }
    }
    pub(in crate::ui) fn submit_search(self: &Rc<Self>) -> bool {
        if self.scope() == Scope::Local {
            return false;
        }
        let term = self.search.text();
        if !term.trim().is_empty() {
            self.remember_query(&term);
            self.reset_query();
            self.view_state().borrow_mut().submitted = true;
            self.refresh();
        }
        true
    }
    fn run_keyword(self: &Rc<Self>, scope: Scope, term: &str, options: Vec<String>) {
        let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
        self.nav
            .borrow_mut()
            .open(Page::Search(term.to_owned()), offset, None);
        self.reset_query();
        {
            let view = self.view_state();
            let mut view = view.borrow_mut();
            if let Scope::One(key) = &scope {
                let mut feed = self.initial_feed(key, Kind::Search);
                feed.options = options;
                view.feeds.insert((key.clone(), Kind::Search), feed);
            }
            view.scope = Some(scope);
            view.submitted = true;
        }
        self.remember_query(term);
        self.refresh();
    }
    fn open_tag(self: &Rc<Self>, key: String, script: String, target: browse::TagDestination) {
        match target.kind {
            browse::TagKind::Search => {
                self.run_keyword(Scope::One(key), &target.keyword, target.options)
            }
            browse::TagKind::Category => {
                let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
                self.nav.borrow_mut().open(
                    Page::TagCategory {
                        key: key.clone(),
                        script,
                        title: target.keyword,
                    },
                    offset,
                    None,
                );
                let feed = Feed {
                    channel: target.channel,
                    options: target.options,
                    ..Feed::default()
                };
                self.view_state()
                    .borrow_mut()
                    .feeds
                    .insert((key, Kind::Category), feed);
                self.refresh();
            }
        }
    }

    pub(super) fn tags(
        self: &Rc<Self>,
        body: &gtk::Box,
        source: &Source,
        tags: &[String],
        labels: &HashMap<String, String>,
        action: TagAction<'_>,
    ) {
        if tags.is_empty() {
            return;
        }
        let flow = books::flow(7, 6);
        flow.set_homogeneous(false);
        flow.set_halign(gtk::Align::Start);
        let detail = match action {
            TagAction::Details(detail) => Some(detail),
            _ => None,
        };
        for tag in browse::display_tags(tags, labels, detail) {
            let term = tag.label;
            let text = label(&term, "");
            text.set_max_width_chars(16);
            let chip = gtk::Button::builder()
                .child(&text)
                .tooltip_text(&term)
                .css_classes(["pill"])
                .build();
            let keyword = tag.keyword;
            let key = source.key.clone();
            name(
                &chip,
                &tr_format!("搜索标签 {term}", "搜尋標籤 {term}", "Search Tag {term}"),
            );
            let weak = Rc::downgrade(self);
            match action {
                TagAction::Details(_) => {
                    let request = source.scoped(
                        json!({"op":"tagTarget","keyword":keyword,"namespace":tag.namespace}),
                    );
                    let script = source.script_digest.clone();
                    chip.connect_clicked(move |_| {
                        let Some(ui) = weak.upgrade() else { return };
                        let key = key.clone();
                        let script = script.clone();
                        ui.request(request.clone(), move |ui, result| match result {
                            Ok(target) => ui.open_tag(key, script, target),
                            Err(code) => ui.toast(message(&code)),
                        });
                    });
                }
                TagAction::Suggestions(custom) if custom.contains(&keyword) => {
                    #[derive(serde::Deserialize)]
                    struct Input {
                        keyword: String,
                    }
                    let request = source.scoped(json!({"op":"tagInput","keyword":keyword}));
                    chip.connect_clicked(move |_| {
                        let Some(ui) = weak.upgrade() else { return };
                        let scope = Scope::One(key.clone());
                        let fallback = keyword.clone();
                        ui.request(request.clone(), move |ui, result: Result<Input, String>| {
                            let query = match result {
                                Ok(input) if !input.keyword.trim().is_empty() => input.keyword,
                                Err(code) if code == "stale" => return,
                                _ => fallback,
                            };
                            ui.run_keyword(scope, &query, vec![]);
                        });
                    });
                }
                _ => {
                    let target = match action {
                        TagAction::Suggestions(_) => self.scope(),
                        _ => Scope::One(key),
                    };
                    chip.connect_clicked(move |_| {
                        if let Some(ui) = weak.upgrade() {
                            ui.run_keyword(target.clone(), &keyword, vec![]);
                        }
                    });
                }
            }
            books::append_card(&flow, &chip);
        }
        body.append(&flow);
    }
    fn forget_query(self: &Rc<Self>, term: Option<&str>) {
        if let Err(msg) = self.library.borrow_mut().save(|s| s.online.forget(term)) {
            self.toast(msg);
        }
        self.refresh();
    }

    fn search_history(self: &Rc<Self>, body: &gtk::Box) {
        let history = &self.library.borrow().state.online.history;
        if history.is_empty() {
            return;
        }
        let recent = group(body, tr("最近搜索"));
        let clear = icon_button("edit-clear-all-symbolic", tr("清空搜索历史"));
        let weak = Rc::downgrade(self);
        clear.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.forget_query(None);
            }
        });
        recent.set_header_suffix(Some(&clear));
        for term in history {
            let query = term.clone();
            let entry = row(term, "");
            entry.add_prefix(&gtk::Image::from_icon_name("document-open-recent-symbolic"));
            entry.set_activatable(true);
            let weak = Rc::downgrade(self);
            entry.connect_activated(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.run_keyword(ui.scope(), &query, vec![]);
                }
            });
            let remove = icon_button(
                "edit-delete-symbolic",
                &tr_format!(
                    "删除搜索记录 {term}",
                    "刪除搜尋紀錄 {term}",
                    "Remove Search {term}"
                ),
            );
            remove.add_css_class("flat");
            remove.set_valign(gtk::Align::Center);
            let weak = Rc::downgrade(self);
            let query = term.clone();
            remove.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.forget_query(Some(&query));
                }
            });
            entry.add_suffix(&remove);
            recent.add(&entry);
        }
    }
    fn search_targets(self: &Rc<Self>, body: &gtk::Box, sources: &[Source], scope: &Scope) {
        let default = self.library.borrow().state.online.scope == *scope;
        let group = group(body, if default { "" } else { tr("搜索选项") });
        let mut choices = vec![Choice {
            id: "local".into(),
            title: tr("本地漫画").into(),
        }];
        choices.extend(sources.iter().enumerate().map(|(i, s)| Choice {
            id: i.to_string(),
            title: s.name.clone(),
        }));
        if sources.len() > 1 || matches!(scope, Scope::Multi(_)) {
            choices.push(Choice {
                id: "multi".into(),
                title: tr("多个漫画源").into(),
            });
        }
        let keys: Vec<_> = sources.iter().map(|s| s.key.clone()).collect();
        let selected = match scope {
            Scope::One(key) => keys
                .iter()
                .position(|k| k == key)
                .map(|i| i.to_string())
                .unwrap_or_else(|| {
                    choices.push(Choice {
                        id: "disabled".into(),
                        title: tr("原漫画源不可用").into(),
                    });
                    "disabled".into()
                }),
            Scope::Local => "local".into(),
            Scope::Multi(_) => "multi".into(),
        };
        let ids = keys.clone();
        group.add(
            &self.picker(tr("搜索范围"), &selected, choices, move |ui, id| {
                let scope = match id {
                    "multi" => Scope::Multi(Vec::new()),
                    "local" => Scope::Local,
                    _ => match id.parse().ok().and_then(|i: usize| ids.get(i)) {
                        Some(key) => Scope::One(key.clone()),
                        None => return,
                    },
                };
                ui.view_state().borrow_mut().scope = Some(scope);
                ui.refresh();
            }),
        );
        if !default {
            let save = gtk::Button::with_label(tr("设为默认"));
            let weak = Rc::downgrade(self);
            save.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    let current = ui.scope();
                    if let Err(msg) = ui.library.borrow_mut().save(|s| s.online.scope = current) {
                        ui.toast(msg);
                    }
                    ui.refresh();
                }
            });
            group.set_header_suffix(Some(&save));
        }
        if let Scope::Multi(subset) = scope {
            let targets = adw::ExpanderRow::builder()
                .title(tr("选择漫画源"))
                .expanded(self.view_state().borrow().selecting)
                .build();
            let view = self.view_state();
            targets.connect_expanded_notify(move |row| {
                view.borrow_mut().selecting = row.is_expanded()
            });
            for source in sources {
                let key = source.key.clone();
                let active = subset.is_empty() || subset.contains(&key);
                let toggle = adw::SwitchRow::builder()
                    .use_markup(false)
                    .title(&source.name)
                    .active(active)
                    .build();
                let all = keys.clone();
                let weak = Rc::downgrade(self);
                toggle.connect_active_notify(move |row| {
                    if let Some(ui) = weak.upgrade() {
                        let Scope::Multi(mut set) = ui.scope() else {
                            return;
                        };
                        if set.is_empty() {
                            set = all.clone();
                        }
                        set.retain(|k| k != &key && all.contains(k));
                        if row.is_active() {
                            set.push(key.clone());
                        }
                        if set.is_empty() {
                            ui.toast(tr("请至少选择一个漫画源"));
                        } else {
                            if set.len() == all.len() {
                                set.clear();
                            }
                            ui.view_state().borrow_mut().scope = Some(Scope::Multi(set));
                        }
                        ui.refresh();
                    }
                });
                targets.add_row(&toggle);
            }
            group.add(&targets);
        }
    }
    pub(in crate::ui) fn search_page(self: &Rc<Self>, body: &gtk::Box, term: &str) {
        let scope = self.scope();
        self.view_state().borrow_mut().scope = Some(scope.clone());
        let mut sources = vec![];
        if self.sources.shelf.borrow().is_some()
            || scope != Scope::Local
            || glib::user_data_dir()
                .join(crate::ID)
                .join("Sources/registry.json")
                .is_file()
        {
            if let Some(state) = self.source_state(body) {
                sources = state
                    .items
                    .into_iter()
                    .filter(|s| s.enabled && (s.search || s.direct))
                    .collect();
            }
        }
        if !sources.is_empty() || scope != Scope::Local {
            self.search_targets(body, &sources, &scope);
        }
        if scope == Scope::Local {
            self.books(
                body,
                self.library.borrow().search(term),
                tr("没有符合条件的漫画"),
                false,
            );
            return;
        }
        let targets = scope.targets(sources.iter().map(|s| s.key.clone()).collect());
        let selected: Vec<_> = targets
            .iter()
            .filter_map(|key| sources.iter().find(|s| &s.key == key))
            .collect();
        let term = term.trim();
        if selected.is_empty() {
            group(body, "").add(&self.action(
                tr("管理漫画源"),
                tr("原搜索范围不可用，请选择已经启用的漫画源。"),
                "preferences-system-symbolic",
                |ui| ui.select(Section::Sources),
            ));
            if term.is_empty() {
                self.search_history(body);
            }
            return;
        }
        let submitted = self.view_state().borrow().submitted && !term.is_empty();
        if !term.is_empty() {
            let link = revenera_core::source_is_link(term.to_owned());
            let matchers = selected
                .iter()
                .copied()
                .filter(|s| s.direct)
                .cloned()
                .collect();
            let direct_only = link || !selected.iter().any(|s| s.search);
            self.direct_matches(body, matchers, term, direct_only);
            if direct_only {
                // Never route a pasted URL to keyword search or tag suggestion.
                return;
            }
        }
        if !term.is_empty() && !submitted {
            let button = gtk::Button::builder()
                .label(tr("搜索漫画源"))
                .css_classes(["pill", "suggested-action"])
                .halign(gtk::Align::Center)
                .build();
            let weak = Rc::downgrade(self);
            button.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.submit_search();
                }
            });
            body.append(&button);
        }
        // A private or aggregate draft must never be sent to scripts.
        // One opted-in source suffices to expose the shared local dictionary.
        let aggregate = matches!(scope, Scope::Multi(_));
        let local_only = aggregate || self.library.borrow().state.profile.private_reading;
        let provider = selected
            .iter()
            .find(|s| s.search && (!local_only || s.tag_suggestions))
            .map(|s| s.key.as_str());
        for source in selected.into_iter().filter(|s| s.search) {
            let query = term.to_owned();
            let provide = provider == Some(source.key.as_str());
            self.with_info(body, source, "", move |ui, slot, s, info| {
                if !info.search {
                    return;
                }
                if submitted {
                    ui.feed_section(slot, s, info, Kind::Search, &query);
                } else {
                    if s.builtin == "xkcd" {
                        slot.append(&label(tr("输入 xkcd 期号，例如 614"), "dim-label"));
                    }
                    let suggestions = provide && info.suggest;
                    if !info.tags.is_empty() || suggestions {
                        slot.append(&label(&s.name, "heading"));
                        ui.tags(slot, s, &info.tags, &info.tag_labels, TagAction::Search);
                    }
                    if suggestions && !query.is_empty() {
                        ui.suggest(slot, s, &query, &info.tags, local_only, !aggregate);
                    }
                }
            });
        }
        if term.is_empty() {
            self.search_history(body);
        }
    }

    fn direct_matches(
        self: &Rc<Self>,
        body: &gtk::Box,
        sources: Vec<Source>,
        term: &str,
        direct_only: bool,
    ) {
        #[derive(serde::Deserialize)]
        struct Direct {
            id: Option<String>,
            details: bool,
        }
        let no_match = tr("所选漫画源无法识别这个链接或作品编号。");
        if sources.is_empty() {
            if direct_only {
                body.append(&label(no_match, "dim-label"));
            }
            return;
        }
        let slot = gtk::Box::new(Vertical, 12);
        let pending = direct_only.then(|| label(tr("正在读取漫画源…"), "dim-label"));
        if let Some(loading) = &pending {
            slot.append(loading);
        }
        slot.set_visible(direct_only);
        body.append(&slot);
        let generation = self.generation.get();
        let weak = Rc::downgrade(self);
        let query = term.to_owned();
        glib::timeout_add_local_once(std::time::Duration::from_millis(250), move || {
            let Some(ui) = weak
                .upgrade()
                .filter(|ui| generation == ui.generation.get() && !ui.closed.get())
            else {
                return;
            };
            // Keep multi-source results in the user's order, even when two
            // enabled sources recognise the same identifier.
            let remaining = Rc::new(Cell::new(sources.len()));
            for source in sources {
                let entry = gtk::Box::new(Vertical, 0);
                slot.append(&entry);
                let slot = slot.clone();
                let remaining = remaining.clone();
                let pending = pending.clone();
                let request =
                    source.scoped(json!({"op":"direct","keyword":query,"lane":"gtk:direct"}));
                ui.request(request, move |ui, result: Result<Direct, String>| {
                    match result {
                        Ok(Direct {
                            id: Some(id),
                            details: true,
                        }) => {
                            let work = Work {
                                key: source.key,
                                id: id.clone(),
                            };
                            let title = tr_format!("打开 {}", "打開 {}", "Open {}", source.name);
                            group(&entry, "").add(&ui.action(
                                &title,
                                &id,
                                "go-jump-symbolic",
                                move |ui| {
                                    ui.navigate(Page::Online(work.clone()), None);
                                },
                            ));
                        }
                        Err(code) if direct_only && code != "unsupported" => {
                            ui.browse_error(
                                &group(&entry, &glib::markup_escape_text(&source.name)),
                                &source,
                                &code,
                            );
                        }
                        _ => slot.remove(&entry),
                    }
                    remaining.set(remaining.get() - 1);
                    if remaining.get() == 0 {
                        if let Some(loading) = pending {
                            slot.remove(&loading);
                            if slot.first_child().is_none() {
                                slot.append(&label(no_match, "dim-label"));
                            }
                        }
                        slot.set_visible(slot.first_child().is_some());
                    } else if entry.first_child().is_some() {
                        slot.set_visible(true);
                    }
                });
            }
        });
    }

    fn suggest(
        self: &Rc<Self>,
        slot: &gtk::Box,
        s: &Source,
        term: &str,
        shown: &[String],
        local_only: bool,
        interactive: bool,
    ) {
        #[derive(serde::Deserialize)]
        struct Suggest {
            tags: Vec<String>,
            #[serde(default, rename = "tagLabels")]
            labels: HashMap<String, String>,
            #[serde(default, rename = "customTags")]
            custom: Vec<String>,
        }
        let generation = self.generation.get();
        let source = s.clone();
        let slot = slot.clone();
        let shown = shown.to_vec();
        let query = s.scoped(json!({"op":"suggest","keyword":term,
            "localOnly":local_only,"interactive":interactive}));
        let weak = Rc::downgrade(self);
        glib::timeout_add_local_once(std::time::Duration::from_millis(250), move || {
            let Some(ui) = weak
                .upgrade()
                .filter(|ui| generation == ui.generation.get() && !ui.closed.get())
            else {
                return;
            };
            ui.request(query, move |ui, result: Result<Suggest, String>| {
                if let Ok(mut data) = result {
                    data.tags.retain(|tag| !shown.contains(tag));
                    ui.tags(
                        &slot,
                        &source,
                        &data.tags,
                        &data.labels,
                        TagAction::Suggestions(&data.custom),
                    );
                }
            });
        });
    }
}
