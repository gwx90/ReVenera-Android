use super::*;

impl Ui {
    fn remote_write(self: &Rc<Self>, request: Value) {
        let key = request["key"].as_str().unwrap_or_default().to_owned();
        self.source_call(request, move |ui, _: Value| {
            let nav = ui.nav.borrow();
            for state in
                std::iter::once(&nav.browse).chain(nav.history.iter().map(|place| &place.browse))
            {
                if let Some(feed) = state
                    .borrow_mut()
                    .feeds
                    .get_mut(&(key.clone(), Kind::Remote))
                {
                    feed.reset();
                }
            }
            drop(nav);
            ui.refresh();
            ui.toast(tr("网络收藏已更新"));
        });
    }

    pub(super) fn remote_dialog(self: &Rc<Self>, book: &Book) {
        let mut book = book.clone();
        for place in self.nav.borrow().history.iter().rev() {
            if let Some(feed) = place
                .browse
                .borrow()
                .feeds
                .get(&(book.key.clone(), Kind::Remote))
            {
                if let Some(found) = feed.books.iter().find(|b| b.id == book.id) {
                    book.favorite_id = found.favorite_id.clone();
                    break;
                }
            }
        }
        self.source_call(
            json!({"op":"remoteFolders","key":book.key,"id":book.id}),
            move |ui, remote| ui.show_remote_dialog(book, remote),
        );
    }

    fn show_remote_dialog(self: &Rc<Self>, book: Book, mut remote: Remote) {
        let ui = self;
        remote
            .folders
            .retain(|f| remote.all_id.as_ref() != Some(&f.id));
        if !remote.can_modify {
            ui.toast(tr("此漫画源只允许查看网络收藏"));
            return;
        }
        if remote.folders.is_empty() {
            ui.toast(tr("请先在网络收藏中新建文件夹"));
            return;
        }
        let rows = list();
        let folders = remote.folders;
        let titles = folders
            .iter()
            .map(|f| {
                if f.selected {
                    tr_format!("{} · 已收藏", "{} · 已收藏", "{} · Saved", f.title)
                } else {
                    f.title.clone()
                }
            })
            .collect::<Vec<_>>();
        let picker = adw::ComboRow::builder()
            .title(tr("网络收藏夹"))
            .use_markup(false)
            .model(&gtk::StringList::new(
                &titles.iter().map(String::as_str).collect::<Vec<_>>(),
            ))
            .build();
        rows.append(&picker);
        let prompt = |selected: bool| {
            if selected {
                tr("移出网络收藏")
            } else {
                tr("加入网络收藏")
            }
        };
        let d = dialog(tr("网络收藏"), &rows, prompt(folders[0].selected));
        let folders = Rc::new(folders);
        picker.connect_selected_notify(glib::clone!(
            #[weak]
            d,
            #[strong]
            folders,
            move |p| {
                if let Some(folder) = folders.get(p.selected() as usize) {
                    d.set_response_label("apply", prompt(folder.selected));
                }
            }
        ));
        let ui = ui.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await != "apply" || ui.closed.get() {
                return;
            }
            let Some(folder) = folders.get(picker.selected() as usize) else {
                return;
            };
            let mut request = json!({"op":"remoteFavorite","key":book.key,"id":book.id,"folder":folder.id,"enabled":!folder.selected});
            if folder.selected && !book.favorite_id.is_empty() {
                request["favoriteId"] = json!(book.favorite_id);
            }
            ui.remote_write(request);
        });
    }

    pub(super) fn remote_favorites(self: &Rc<Self>, body: &gtk::Box, state: &State, current: &str) {
        let enabled = state.items.iter().filter(|s| s.enabled).collect::<Vec<_>>();
        let source = enabled
            .iter()
            .find(|s| s.key == current)
            .or_else(|| enabled.iter().find(|s| s.key == state.selected))
            .or_else(|| enabled.first());
        let Some(source) = source else {
            self.empty(
                body,
                Section::Favorites,
                tr("请先添加或启用支持网络收藏的漫画源。"),
            );
            self.link(body, Section::Sources);
            return;
        };
        let picker = group(body, tr("网络收藏"));
        let options = enabled
            .iter()
            .map(|s| Choice {
                id: s.key.clone(),
                title: s.name.clone(),
            })
            .collect();
        picker.add(&self.picker(tr("漫画源"), &source.key, options, |ui, key| {
            ui.view_state().borrow_mut().collection.remote = Some(key.to_owned());
            ui.refresh();
        }));
        let key = source.key.clone();
        picker.set_header_suffix(Some(&self.tool(
            "view-refresh-symbolic",
            tr("刷新网络收藏"),
            move |ui| {
                ui.view_state()
                    .borrow_mut()
                    .feeds
                    .remove(&(key.clone(), Kind::Remote));
                ui.refresh();
            },
        )));
        self.with_info(body, source, "", |ui, slot, s, info| {
            if !info.remote {
                slot.append(&label(tr("此漫画源不提供网络收藏。"), "dim-label"));
                return;
            }
            let s = s.clone();
            let slot = slot.clone();
            let loading = label(tr("正在读取网络收藏…"), "dim-label");
            slot.append(&loading);
            ui.request(
                json!({"op":"remoteFolders","key":s.key}),
                move |ui, result| {
                    slot.remove(&loading);
                    match result {
                        Err(code) => ui.browse_error(&group(&slot, ""), &s, &code),
                        Ok(remote) => ui.show_remote(&slot, &s, remote),
                    }
                },
            );
        });
    }

    fn show_remote(self: &Rc<Self>, body: &gtk::Box, source: &Source, remote: Remote) {
        let folders = group(body, tr("网络收藏夹"));
        let tools = gtk::Box::new(Horizontal, 6);
        folders.set_header_suffix(Some(&tools));
        if remote.can_create {
            let key = source.key.clone();
            tools.append(&self.tool(
                "folder-new-symbolic",
                tr("新建网络收藏夹"),
                move |ui| {
                    let key = key.clone();
                    ui.edit_name(tr("新建网络收藏夹"), "", move |ui, name| {
                        ui.remote_write(json!({"op":"remoteCreate","key":key,"name":name}))
                    });
                },
            ));
        }
        let Some(first) = remote.folders.first() else {
            folders.add(&row(tr("还没有网络收藏夹"), ""));
            return;
        };
        let current = {
            let view = self.view_state();
            let mut view = view.borrow_mut();
            let feed = view
                .feeds
                .entry((source.key.clone(), Kind::Remote))
                .or_default();
            if !remote.folders.iter().any(|f| f.id == feed.channel) {
                feed.channel = first.id.clone();
                feed.reset();
            }
            feed.channel.clone()
        };
        let sync_id = current.clone();
        let sync_key = source.key.clone();
        let initial = remote
            .folders
            .iter()
            .find(|f| f.id == current)
            .map(|f| format!("{} · {}", source.name, f.title))
            .unwrap_or_default();
        tools.append(&self.tool(
            "folder-download-symbolic",
            tr("同步到本地收藏"),
            move |ui| ui.sync_folder(&sync_key, &sync_id, &initial),
        ));
        if remote.can_delete && remote.all_id.as_ref() != Some(&current) {
            let key = source.key.clone();
            let folder = current.clone();
            tools.append(&self.tool(
                "user-trash-symbolic",
                tr("删除网络收藏夹"),
                move |ui| {
                    let req = json!({"op":"remoteDelete","key":key,"folder":folder});
                    ui.confirm(
                        tr("删除网络收藏夹？"),
                        tr("此操作会更改漫画源中的收藏，其他设备也会受到影响。"),
                        tr("确认删除"),
                        move |ui| ui.remote_write(req),
                    );
                },
            ));
        }
        let key = source.key.clone();
        let options = remote
            .folders
            .into_iter()
            .map(|f| Choice {
                id: f.id,
                title: f.title,
            })
            .collect();
        folders.add(
            &self.picker(tr("网络文件夹"), &current, options, move |ui, id| {
                if let Some(feed) = ui
                    .view_state()
                    .borrow_mut()
                    .feeds
                    .get_mut(&(key.clone(), Kind::Remote))
                {
                    feed.channel = id.to_owned();
                    feed.reset();
                }
                ui.refresh();
            }),
        );
        self.load_feed(body, source, Kind::Remote, "");
    }
}
