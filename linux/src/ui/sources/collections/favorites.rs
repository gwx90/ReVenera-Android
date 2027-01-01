use super::*;

impl Ui {
    pub(super) fn favorites(
        self: &Rc<Self>,
        body: &gtk::Box,
        state: &Rc<Collection>,
        sources: &State,
    ) {
        let remote = self.view_state().borrow().collection.remote.clone();
        let tabs = gtk::Box::new(Horizontal, 0);
        tabs.add_css_class("linked");
        tabs.set_halign(gtk::Align::Center);
        let local = gtk::ToggleButton::with_label(tr("本地收藏"));
        let network = gtk::ToggleButton::with_label(tr("网络收藏"));
        network.set_group(Some(&local));
        for (button, is_remote) in [(local, false), (network, true)] {
            button.set_active(remote.is_some() == is_remote);
            let weak = Rc::downgrade(self);
            button.connect_toggled(move |b| {
                if b.is_active() {
                    if let Some(ui) = weak.upgrade() {
                        ui.view_state().borrow_mut().collection.remote =
                            is_remote.then(String::new);
                        ui.refresh();
                    }
                }
            });
            tabs.append(&button);
        }
        body.append(&tabs);
        if let Some(key) = remote {
            self.remote_favorites(body, sources, &key);
            return;
        }
        let filters = group(body, tr("收藏夹"));
        let stored = self.view_state();
        let folder = stored.borrow().collection.folder.clone();
        let folder = state
            .folders
            .iter()
            .find(|v| **v == folder)
            .cloned()
            .unwrap_or_default();
        let mut folders = choices(&[("", tr("全部收藏"))]);
        folders.extend(state.folders.iter().map(|f| Choice {
            id: f.clone(),
            title: f.clone(),
        }));
        let folder_row = self.picker(tr("文件夹"), &folder, folders, |ui, name| {
            ui.view_state().borrow_mut().collection.folder = name.into();
            ui.refresh();
        });
        filters.add(&folder_row);
        let tools = gtk::Box::new(Horizontal, 6);
        tools.append(&self.tool("folder-new-symbolic", tr("新建收藏夹"), |ui| {
            ui.edit_name(tr("新建收藏夹"), "", |ui, name| {
                let view = ui.view_state();
                ui.change_library(json!({"op":"folder","folder":name}), move |_, _| {
                    view.borrow_mut().collection.folder = name
                });
            });
        }));
        tools.append(&self.folder_menu(&folder, state));
        filters.set_header_suffix(Some(&tools));
        let sort = stored.borrow().collection.sort.clone();
        filters.add(&self.picker(
            tr("显示顺序"),
            &sort,
            choices(&[
                ("", tr("收藏夹顺序")),
                ("title", tr("书名升序")),
                ("reverse", tr("书名降序")),
                ("source", tr("漫画源")),
            ]),
            |ui, sort| {
                ui.view_state().borrow_mut().collection.sort = sort.into();
                ui.refresh();
            },
        ));
        let field = gtk::SearchEntry::builder()
            .placeholder_text(tr("搜索收藏中的漫画、作者或标签"))
            .build();
        name(&field, tr("搜索收藏"));
        field.set_text(&stored.borrow().collection.query);
        body.append(&field);
        let slot = gtk::Box::new(Vertical, 12);
        body.append(&slot);
        self.favorite_rows(&slot, state);
        let weak = Rc::downgrade(self);
        field.connect_changed(move |field| {
            if let Some(ui) = weak.upgrade() {
                ui.view_state().borrow_mut().collection.query = field.text().into();
                if let Some(state) = ui.snapshot() {
                    ui.favorite_rows(&slot, &state);
                }
            }
        });
    }

    fn favorite_rows(self: &Rc<Self>, slot: &gtk::Box, state: &Collection) {
        while let Some(child) = slot.first_child() {
            slot.remove(&child);
        }
        self.buttons.borrow_mut().clear();
        let view = self.view_state();
        let view = view.borrow();
        let filter = &view.collection;
        let query = filter.query.trim().to_lowercase();
        let lib = self.library.borrow();
        let sources = self.sources.state();
        let mut entries = Vec::new();
        let mut seen = std::collections::HashSet::new();
        for entry in &state.favorites {
            let book = &entry.book;
            if (!filter.folder.is_empty()
                && state.folders.contains(&filter.folder)
                && entry.folder != filter.folder)
                || !seen.insert(book.work())
            {
                continue;
            }
            let title = if book.key == LOCAL && lib.books.contains(&book.id) {
                lib.display_name(&book.id)
            } else {
                book.title.as_str()
            };
            let source = sources
                .as_ref()
                .and_then(|s| s.items.iter().find(|s| s.key == book.key))
                .map_or_else(
                    || {
                        if book.key == LOCAL {
                            if lib.books.contains(&book.id) {
                                tr("本地漫画")
                            } else {
                                tr("缺少本地副本")
                            }
                        } else {
                            &book.key
                        }
                    },
                    |s| s.name.as_str(),
                );
            if [title, &book.subtitle, source]
                .into_iter()
                .chain(book.tags.iter().map(String::as_str))
                .any(|v| v.to_lowercase().contains(&query))
            {
                entries.push((entry, title, source));
            }
        }
        match filter.sort.as_str() {
            "title" => entries.sort_by_key(|(_, title, _)| *title),
            "reverse" => entries.sort_by_key(|(_, title, _)| std::cmp::Reverse(*title)),
            "source" => entries.sort_by_key(|(_, _, s)| *s),
            _ => {}
        }
        if entries.is_empty() {
            slot.append(&label(
                if query.is_empty() {
                    tr("还没有收藏，打开漫画详情即可收藏。")
                } else {
                    tr("没有符合条件的收藏")
                },
                "dim-label",
            ));
            return;
        }
        let count = entries.len();
        let shelf = books::flow(6, 12);
        shelf.set_min_children_per_line(2);
        for (entry, title, source) in entries
            .into_iter()
            .take(books::BATCH * (1 + self.nav.borrow().batch))
        {
            let book = &entry.book;
            let card = gtk::Box::new(Vertical, 6);
            card.set_valign(gtk::Align::Start);
            let open = gtk::Box::new(Vertical, 6);
            if book.key == LOCAL && lib.books.contains(&book.id) {
                open.append(&cover::Cover::new(&self.cover(&book.id, 0)));
            } else if book.key != LOCAL && !book.cover.is_empty() {
                open.append(&self.online_cover(&book.key, &book.cover));
            } else {
                // A source may not expose a cover that can be kept offline.
                let avatar = adw::Avatar::new(56, Some(title), true);
                avatar.set_valign(gtk::Align::Center);
                let panel = gtk::Box::new(Vertical, 0);
                panel.set_valign(gtk::Align::Fill);
                avatar.set_vexpand(true);
                panel.add_css_class("cover");
                panel.append(&avatar);
                open.append(&cover::Cover::new(panel.upcast_ref()));
            }
            let title_line = label(title, "heading");
            title_line.set_max_width_chars(10);
            open.append(&title_line);
            let caption = label(&format!("{source} · {}", entry.folder), "caption");
            caption.add_css_class("dim-label");
            caption.set_max_width_chars(15);
            open.append(&caption);
            let b = gtk::Button::builder()
                .child(&open)
                .tooltip_text(title)
                .css_classes(["flat", "book"])
                .build();
            name(
                &b,
                &tr_format!(
                    "打开 {title}，{source}",
                    "打開 {title}，{source}",
                    "Open {title}, {source}"
                ),
            );
            let identity = book.work().identity();
            self.buttons
                .borrow_mut()
                .insert(identity.clone(), b.clone());
            let weak = Rc::downgrade(self);
            let direct = lib.state.direct_read;
            let resume = book.clone();
            let available = state
                .downloads
                .iter()
                .filter(|j| j.readable() && j.book.work() == book.work());
            let offline = lib.state.online.resume(&book.work()).map_or_else(
                || available.clone().next().is_some(),
                |p| available.clone().any(|j| j.chapter.matches_id(&p.chapter)),
            );
            let open = move |ui: &Rc<Self>, read| {
                if read {
                    ui.open_saved(&resume, None, None, offline);
                } else if resume.key == LOCAL {
                    if ui.library.borrow().books.contains(&resume.id) {
                        ui.details(&resume.id);
                    } else {
                        ui.warn(tr("书库副本不存在。"), false);
                    }
                } else {
                    ui.navigate(Page::Online(resume.work()), Some(identity.clone()));
                }
            };
            let activate = open.clone();
            b.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    activate(&ui, direct)
                }
            });
            card.append(&b);
            let actions = gtk::Box::new(Horizontal, 6);
            actions.set_halign(gtk::Align::Center);
            let (icon, hint) = if direct {
                ("dialog-information-symbolic", tr("查看详情"))
            } else {
                ("media-playback-start-symbolic", tr("直接阅读"))
            };
            actions.append(&self.tool(icon, &format!("{hint} {title}"), move |ui| {
                open(ui, !direct)
            }));
            let data = book.clone();
            let from = entry.folder.clone();
            actions.append(&self.tool(
                "view-more-symbolic",
                &tr_format!(
                    "管理收藏 {title}",
                    "管理收藏 {title}",
                    "Manage Favorite {title}"
                ),
                move |ui| ui.favorite_dialog(&data, &[], Some(&from)),
            ));
            if entry.updated {
                actions.append(&gtk::Image::from_icon_name("mail-unread-symbolic"));
            }
            card.append(&actions);
            books::append_card(&shelf, &card);
        }
        slot.append(&shelf);
        if count > books::BATCH * (1 + self.nav.borrow().batch) {
            let button = gtk::Button::builder()
                .label(tr("显示更多收藏"))
                .halign(gtk::Align::Center)
                .build();
            let weak = Rc::downgrade(self);
            button.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.nav.borrow_mut().batch += 1;
                    ui.refresh_collection();
                }
            });
            slot.append(&button);
        }
    }

    pub(in crate::ui) fn local_folder(self: &Rc<Self>, id: &str) {
        let book = collection::local(id, self.library.borrow().display_name(id));
        if self.snapshot().is_some() {
            self.favorite_dialog(&book, &[], None);
        } else {
            let generation = self.generation.get();
            self.change_library(Value::Null, move |ui, _| {
                if generation == ui.generation.get() {
                    ui.favorite_dialog(&book, &[], None);
                }
            });
        }
    }

    pub(in crate::ui) fn favorite_detail(self: &Rc<Self>, work: &Work) {
        let detail = self.view_state().borrow().detail.clone();
        if let Some(d) = detail.filter(|d| d.book.work() == *work) {
            self.favorite_dialog(&d.book, &d.chapters, None);
        }
    }

    fn favorite_dialog(self: &Rc<Self>, book: &Book, chapters: &[Chapter], folder: Option<&str>) {
        let Some(state) = self.snapshot() else {
            self.toast(tr("正在读取收藏，请稍后重试。"));
            return;
        };
        let entry = state
            .favorites
            .iter()
            .find(|e| e.book.work() == book.work() && folder.is_none_or(|f| e.folder == f));
        let default = self.library.borrow().state.favorite_folder.clone();
        let from = entry.map_or_else(
            || {
                if state.folders.contains(&default) {
                    default
                } else {
                    DEFAULT.into()
                }
            },
            |e| e.folder.clone(),
        );
        let picker = adw::ComboRow::builder()
            .title(tr("收藏到"))
            .use_markup(false)
            .model(&gtk::StringList::new(
                &state.folders.iter().map(String::as_str).collect::<Vec<_>>(),
            ))
            .selected(state.folders.iter().position(|f| *f == from).unwrap_or(0) as u32)
            .build();
        let create = adw::EntryRow::builder()
            .title(tr("或新建收藏夹"))
            .activates_default(true)
            .build();
        let rows = list();
        rows.append(&picker);
        rows.append(&create);
        let copy = adw::SwitchRow::builder()
            .title(tr("保留原收藏夹中的漫画"))
            .build();
        let items = state
            .favorites
            .iter()
            .filter(|e| e.folder == from)
            .collect::<Vec<_>>();
        let original = items.iter().position(|e| e.book.work() == book.work());
        let position = adw::SpinRow::with_range(1., items.len().max(1) as f64, 1.);
        position.set_title(tr("在原收藏夹中的位置"));
        if let Some(index) = original {
            rows.append(&copy);
            if items.len() > 1 {
                position.set_value((index + 1) as f64);
                rows.append(&position);
            }
        }
        let title = if book.key == LOCAL && self.library.borrow().books.contains(&book.id) {
            self.library.borrow().display_name(&book.id).to_owned()
        } else {
            book.title.clone()
        };
        let d = dialog(&title, &rows, tr("保存收藏"));
        if entry.is_some() {
            d.add_response("remove", tr("移出收藏夹"));
            d.set_response_appearance("remove", adw::ResponseAppearance::Destructive);
        }
        let ui = self.clone();
        let book = book.clone();
        let chapters = chapters.to_vec();
        let stamp = self
            .view_state()
            .borrow()
            .detail
            .as_ref()
            .filter(|d| d.book.work() == book.work())
            .map(|d| d.update_time.clone());
        glib::spawn_future_local(async move {
            let answer = d.choose_future(Some(&ui.window)).await;
            if ui.closed.get() || answer == "cancel" {
                return;
            }
            let mut folder = state
                .folders
                .get(picker.selected() as usize)
                .cloned()
                .unwrap_or_default();
            let new = create.text().trim().to_owned();
            if !new.is_empty() {
                folder = new;
            }
            let index = position.value() as usize - 1;
            let request = if answer == "remove" {
                json!({"op":"unfavorite","key":book.key,"id":book.id,"folder":from})
            } else if original.is_some() && folder == from {
                if original == Some(index) {
                    return;
                }
                json!({"op":"reorder","key":book.key,"id":book.id,"folder":from,"index":index})
            } else {
                let mut req =
                    json!({"op":"favorite","book":book,"folder":folder,"copy":copy.is_active()});
                if original.is_some() {
                    req["from"] = json!(from);
                }
                if !chapters.is_empty() {
                    req["chapters"] = json!(chapters);
                    req["updateTime"] = json!(stamp);
                }
                req
            };
            let done = move |ui: &Rc<Ui>, state: &Collection| {
                let saved = state.find(&book.work()).is_some();
                if book.key == LOCAL && ui.library.borrow().books.contains(&book.id) {
                    if let Err(msg) = ui.library.borrow_mut().save(|s| {
                        if saved {
                            s.favorites.insert(book.id.clone());
                        } else {
                            s.favorites.remove(&book.id);
                        }
                    }) {
                        ui.warn(msg, false);
                        return;
                    }
                    if matches!(ui.nav.borrow().page, Page::Details(_)) {
                        ui.refresh();
                    }
                }
                ui.toast(if saved {
                    tr("收藏已保存")
                } else {
                    tr("已移出收藏夹")
                });
            };
            if answer != "remove" && !state.folders.contains(&folder) {
                ui.change_library(json!({"op":"folder","folder":folder}), move |ui, _| {
                    ui.change_library(request, done)
                });
            } else {
                ui.change_library(request, done);
            }
        });
    }
}
