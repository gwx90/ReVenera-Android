use super::*;

// GTK owns the queue and completion handlers. Workers touch only the shared
// shelf and byte buffers. A navigation or account change invalidates the queue.
impl Ui {
    pub(super) fn view_state(&self) -> Rc<RefCell<View>> {
        self.nav.borrow().browse.clone()
    }

    pub(super) fn invalidate_source(&self, key: &str) {
        self.sources.images.borrow_mut().clear();
        self.sources.settings.take();
        self.sources
            .rank_labels
            .borrow_mut()
            .retain(|(source, _), _| !key.is_empty() && source != key);
        let nav = self.nav.borrow();
        nav.browse.borrow_mut().invalidate(key);
        for place in &nav.history {
            place.browse.borrow_mut().invalidate(key);
        }
    }

    fn drain(&self) {
        while self.sources.running.get() < 4 {
            let Some(job) = self.sources.jobs.borrow_mut().pop_front() else {
                break;
            };
            self.sources.running.set(self.sources.running.get() + 1);
            job();
        }
    }

    pub(in crate::ui) fn browse_job<T: Send + 'static>(
        self: &Rc<Self>,
        image: bool,
        work: impl FnOnce(Arc<SourceShelf>) -> Result<T, String> + Send + 'static,
        done: impl FnOnce(&Rc<Self>, Result<T, String>) + 'static,
    ) {
        let Some(shelf) = self.sources.shelf.borrow().clone() else {
            return;
        };
        let token = self.sources.request.get();
        let weak = Rc::downgrade(self);
        let task = Box::new(move || {
            glib::spawn_future_local(async move {
                let Some(ui) = weak.upgrade() else { return };
                if token == ui.sources.request.get() && !ui.closed.get() {
                    let result = gio::spawn_blocking(move || work(shelf))
                        .await
                        .unwrap_or_else(|_| Err("source_error".into()));
                    if token == ui.sources.request.get() && !ui.closed.get() {
                        done(&ui, result);
                    }
                }
                ui.sources.running.set(ui.sources.running.get() - 1);
                ui.drain();
            });
        });
        if image {
            self.sources.jobs.borrow_mut().push_back(task)
        } else {
            self.sources.jobs.borrow_mut().push_front(task)
        }
        self.drain();
    }

    pub(super) fn request<T: DeserializeOwned + Send + 'static>(
        self: &Rc<Self>,
        request: Value,
        done: impl FnOnce(&Rc<Self>, Result<T, String>) + 'static,
    ) {
        self.browse_job(false, move |shelf| perform(&shelf, request), done);
    }

    pub(in crate::ui) fn browse_error(
        self: &Rc<Self>,
        group: &adw::PreferencesGroup,
        s: &Source,
        code: &str,
    ) {
        if matches!(code, "login_required" | "login_expired") {
            if code == "login_expired" {
                self.invalidate_source(&s.key);
            }
            // Expiration rotates the session before the error reaches GTK.
            // Bind the new form to that session, never to another script.
            let state = self.sources.state();
            let Some(current) = state.as_ref().and_then(|state| {
                state.items.iter().find(|item| {
                    item.enabled && item.key == s.key && item.script_digest == s.script_digest
                })
            }) else {
                group.add(&row(message("stale"), ""));
                return;
            };
            group.add(&row(message(code), tr("登录后将在此处重试。")));
            self.login_actions(group, current, state.as_ref().is_some_and(|s| s.persistent));
        } else {
            let key = s.key.clone();
            group.add(&self.action(
                tr("重试"),
                message(code),
                "view-refresh-symbolic",
                move |ui| {
                    let view = ui.view_state();
                    for ((source, _), feed) in &mut view.borrow_mut().feeds {
                        if source == &key && feed.error.take().is_some() {
                            feed.request_next = true;
                        }
                    }
                    ui.refresh();
                },
            ));
        }
    }

    pub(super) fn with_info(
        self: &Rc<Self>,
        body: &gtk::Box,
        s: &Source,
        channel: &str,
        done: impl FnOnce(&Rc<Self>, &gtk::Box, &Source, &Rc<Info>) + 'static,
    ) {
        let slot = gtk::Box::new(Vertical, 18);
        body.append(&slot);
        let key = (s.key.clone(), channel.to_owned());
        self.view_state().borrow_mut().observe(s);
        let cached = self.view_state().borrow().info.get(&key).cloned();
        if let Some(info) = cached {
            done(self, &slot, s, &info);
            return;
        }
        let loading = label(tr("正在读取漫画源…"), "dim-label");
        slot.append(&loading);
        let source = s.clone();
        let kind = match self.nav.borrow().page {
            Page::List(Section::Categories) | Page::TagCategory { .. } => "category",
            Page::List(Section::Explore) => "discover",
            Page::Online(_) => "detail",
            _ => "search",
        };
        self.request(
            s.scoped(json!({"op":"browseInfo","channel":channel,"kind":kind})),
            move |ui, result: Result<Info, String>| {
                slot.remove(&loading);
                match result {
                    Ok(info) => {
                        if !source.session_id.is_empty() && !info.ranking.is_empty() {
                            ui.sources.rank_labels.borrow_mut().insert(
                                (source.key.clone(), source.session_id.clone()),
                                info.ranking.clone(),
                            );
                        }
                        let info = Rc::new(info);
                        ui.view_state().borrow_mut().info.insert(key, info.clone());
                        done(ui, &slot, &source, &info);
                    }
                    Err(code) => ui.browse_error(
                        &group(&slot, &glib::markup_escape_text(&source.name)),
                        &source,
                        &code,
                    ),
                }
            },
        );
    }

    pub(super) fn initial_feed(&self, key: &str, kind: Kind) -> Feed {
        let mut feed = Feed::default();
        if kind == Kind::Search && revenera_core::source_language_filter(key.into(), String::new())
        {
            feed.language = self.library.borrow().state.profile.search_language.clone();
        }
        feed
    }

    pub(in crate::ui) fn tag_category(self: &Rc<Self>, body: &gtk::Box, key: &str, script: &str) {
        let Some(state) = self.source_state(body) else {
            return;
        };
        let Some(source) = state
            .items
            .iter()
            .find(|s| s.enabled && s.key == key && s.script_digest == script)
        else {
            group(body, "").add(&row(message("stale"), ""));
            return;
        };
        let channel = self.view_state().borrow().feeds[&(source.key.clone(), Kind::Category)]
            .channel
            .clone();
        body.append(&label(&source.name, "heading"));
        self.with_info(body, source, &channel, move |ui, slot, s, info| {
            ui.feed_section(slot, s, info, Kind::Category, "");
        });
    }

    pub(super) fn feed_section(
        self: &Rc<Self>,
        body: &gtk::Box,
        s: &Source,
        info: &Rc<Info>,
        kind: Kind,
        keyword: &str,
    ) {
        let title = match kind {
            Kind::Discover => tr("发现"),
            Kind::Category => tr("分类"),
            Kind::Rank => tr("排行榜"),
            Kind::Search => &s.name,
            Kind::Remote => tr("网络收藏"),
        };
        let header = group(body, &glib::markup_escape_text(title));
        let refresh = icon_button(
            "view-refresh-symbolic",
            &tr_format!("刷新{title}", "刷新{title}", "Refresh {title}"),
        );
        let key = s.key.clone();
        let weak = Rc::downgrade(self);
        refresh.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.feed_change(&key, kind, |_| {});
            }
        });
        if kind != Kind::Rank || s.granted {
            header.set_header_suffix(Some(&refresh));
        }
        let choices = match kind {
            Kind::Discover => info.discover.clone(),
            Kind::Category if matches!(self.nav.borrow().page, Page::TagCategory { .. }) => vec![],
            Kind::Category => info.categories.clone(),
            Kind::Rank if !info.ranking.is_empty() => info.ranking.clone(),
            Kind::Rank => s
                .periods()
                .map(|(id, title)| Choice {
                    id: id.into(),
                    title: title.into(),
                })
                .collect(),
            Kind::Search | Kind::Remote => vec![],
        };
        let channel = {
            let view = self.view_state();
            let mut view = view.borrow_mut();
            let feed = view
                .feeds
                .entry((s.key.clone(), kind))
                .or_insert_with(|| self.initial_feed(&s.key, kind));
            if let Some(first) = choices
                .first()
                .filter(|_| !choices.iter().any(|choice| choice.id == feed.channel))
            {
                feed.channel = first.id.clone();
                feed.options.clear();
                feed.reset();
            }
            feed.channel.clone()
        };
        if !choices.is_empty() {
            let caption = match kind {
                Kind::Rank => tr("榜单"),
                Kind::Category => tr("分类"),
                _ => tr("栏目"),
            };
            let key = s.key.clone();
            header.add(&self.picker(caption, &channel, choices, move |ui, id| {
                ui.feed_change(&key, kind, |feed| {
                    feed.channel = id.to_owned();
                    feed.options.clear();
                });
            }));
        }
        if kind == Kind::Rank && !s.granted {
            header.add(&self.toggle(tr("允许读取排行榜"), message("denied"), "grant", s, false));
            return;
        }
        if kind == Kind::Category && !channel.is_empty() {
            self.with_info(body, s, &channel, move |ui, slot, source, dynamic| {
                ui.filters(&header, source, kind, &dynamic.category_filters, "");
                ui.load_feed(slot, source, kind, "");
            });
        } else {
            if kind == Kind::Search {
                self.filters(&header, s, kind, &info.filters, keyword);
            }
            self.load_feed(body, s, kind, keyword);
        }
    }

    pub(super) fn picker(
        self: &Rc<Self>,
        title: &str,
        current: &str,
        choices: Vec<Choice>,
        changed: impl Fn(&Rc<Self>, &str) + 'static,
    ) -> adw::ComboRow {
        let selected = choices
            .iter()
            .position(|o| o.id == current)
            .unwrap_or_default();
        let model =
            gtk::StringList::new(&choices.iter().map(|o| o.title.as_str()).collect::<Vec<_>>());
        let row = adw::ComboRow::builder()
            .use_markup(false)
            .title(title)
            .model(&model)
            .selected(selected as u32)
            .build();
        let weak = Rc::downgrade(self);
        row.connect_selected_notify(move |row| {
            if let (Some(ui), Some(o)) = (weak.upgrade(), choices.get(row.selected() as usize)) {
                changed(&ui, &o.id);
            }
        });
        row
    }

    fn filters(
        self: &Rc<Self>,
        group: &adw::PreferencesGroup,
        s: &Source,
        kind: Kind,
        filters: &[Filter],
        keyword: &str,
    ) {
        let view = self.view_state();
        let mut view = view.borrow_mut();
        let feed = view.feeds.entry((s.key.clone(), kind)).or_default();
        feed.options = revenera_core::search_selection(
            filters.iter().map(|f| f.value.clone()).collect(),
            std::mem::take(&mut feed.options),
        );
        for (i, filter) in filters.iter().enumerate() {
            if !filter.options.iter().any(|o| o.id == feed.options[i]) {
                feed.options[i] = filter.value.clone();
            }
            let key = s.key.clone();
            group.add(&self.picker(
                &filter.title,
                &feed.options[i],
                filter.options.clone(),
                move |ui, id| {
                    ui.feed_change(&key, kind, |feed| {
                        if let Some(option) = feed.options.get_mut(i) {
                            *option = id.to_owned()
                        }
                    });
                },
            ));
        }
        if kind == Kind::Search
            && revenera_core::source_language_filter(s.key.clone(), keyword.into())
        {
            let languages = [
                ("", tr("全部语言")),
                ("zh", tr("中文")),
                ("en", tr("英语")),
                ("ja", tr("日语")),
            ]
            .into_iter()
            .map(|(id, title)| Choice {
                id: id.into(),
                title: title.into(),
            })
            .collect();
            let key = s.key.clone();
            group.add(
                &self.picker(tr("语言"), &feed.language, languages, move |ui, id| {
                    ui.feed_change(&key, kind, |feed| feed.language = id.to_owned());
                }),
            );
        }
    }

    fn feed_change(self: &Rc<Self>, key: &str, kind: Kind, edit: impl FnOnce(&mut Feed)) {
        {
            let view = self.view_state();
            let mut view = view.borrow_mut();
            let feed = view.feeds.entry((key.into(), kind)).or_default();
            edit(feed);
            feed.reset();
        }
        let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
        self.refresh();
        self.restore_focus(None, offset);
    }

    pub(super) fn load_feed(
        self: &Rc<Self>,
        body: &gtk::Box,
        s: &Source,
        kind: Kind,
        keyword: &str,
    ) {
        let results = gtk::Box::new(Vertical, 12);
        body.append(&results);
        let view = self.view_state();
        let mut state = view.borrow_mut();
        let feed = state.feeds.entry((s.key.clone(), kind)).or_default();
        let load = (feed.page == 0 && feed.error.is_none()) || feed.request_next;
        let data = load.then(|| feed.request(s, kind, keyword));
        drop(state);
        self.feed_results(&results, s, kind, load);
        if let Some(request) = data {
            let source = s.clone();
            self.request(request, move |ui, result| {
                let view = ui.view_state();
                let mut state = view.borrow_mut();
                if let Some(feed) = state.feeds.get_mut(&(source.key.clone(), kind)) {
                    feed.accept(&source.key, result);
                }
                drop(state);
                ui.feed_results(&results, &source, kind, false);
            });
        }
    }

    fn feed_results(self: &Rc<Self>, slot: &gtk::Box, s: &Source, kind: Kind, loading: bool) {
        while let Some(child) = slot.first_child() {
            slot.remove(&child);
        }
        let view = self.view_state();
        let state = view.borrow();
        let Some(feed) = state.feeds.get(&(s.key.clone(), kind)) else {
            return;
        };
        let (books, error, more) = (feed.books.clone(), feed.error.clone(), feed.more);
        drop(state);
        if !books.is_empty() {
            // Blocked comics cannot contribute tags or trigger image requests.
            let visible = self.book_grid(slot, s, books.iter().map(Rc::as_ref), kind == Kind::Rank);
            if s.search && kind != Kind::Remote {
                let mut tags = Vec::new();
                let mut labels = HashMap::new();
                'books: for book in visible {
                    for tag in &book.tags {
                        if !tags.contains(tag) {
                            tags.push(tag.clone());
                            if let Some(label) = book.tag_labels.get(tag) {
                                labels.insert(tag.clone(), label.clone());
                            }
                            if tags.len() == 8 {
                                break 'books;
                            }
                        }
                    }
                }
                self.tags(slot, s, &tags, &labels, search::TagAction::Search);
            }
        }
        if loading {
            slot.append(&label(tr("正在加载…"), "dim-label"));
            return;
        }
        if let Some(code) = error {
            self.browse_error(&group(slot, ""), s, &code);
            return;
        }
        if books.is_empty() {
            slot.append(&label(
                if kind == Kind::Rank {
                    tr("榜单暂无内容")
                } else {
                    tr("没有符合条件的漫画")
                },
                "dim-label",
            ));
        }
        if more {
            let next = gtk::Button::builder()
                .child(&label(tr("加载更多"), ""))
                .halign(gtk::Align::Center)
                .css_classes(["pill"])
                .build();
            name(
                &next,
                &tr_format!(
                    "加载更多 · {} · {}",
                    "加載更多 · {} · {}",
                    "Load More · {} · {}",
                    s.name,
                    match kind {
                        Kind::Search => tr("搜索"),
                        Kind::Discover => tr("发现"),
                        Kind::Category => tr("分类"),
                        Kind::Rank => tr("排行榜"),
                        Kind::Remote => tr("网络收藏"),
                    }
                ),
            );
            let key = s.key.clone();
            let weak = Rc::downgrade(self);
            next.connect_clicked(move |button| {
                if let Some(ui) = weak.upgrade() {
                    button.set_sensitive(false);
                    if let Some(feed) = ui
                        .view_state()
                        .borrow_mut()
                        .feeds
                        .get_mut(&(key.clone(), kind))
                    {
                        feed.request_next = true;
                    }
                    let offset = ui.scroll.borrow().as_ref().map_or(0., |a| a.value());
                    ui.refresh();
                    ui.restore_focus(None, offset);
                }
            });
            slot.append(&next);
        }
    }
}
