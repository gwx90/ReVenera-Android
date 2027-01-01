use super::*;
use std::time::Duration;

impl Ui {
    pub fn receive_update(self: &Rc<Self>, id: &str, cold: bool) {
        if cold && !self.privacy.hidden() {
            self.select(Section::Updates);
        }
        self.window.present();
        self.desk().notification.replace(Some(id.to_owned()));
        self.pending_update();
    }

    pub(super) fn install_update_timer(self: &Rc<Self>) {
        let weak = Rc::downgrade(self);
        glib::timeout_add_local(Duration::from_secs(3600), move || {
            if let Some(ui) = weak.upgrade().filter(|ui| !ui.closed.get()) {
                ui.check_if_enabled();
                glib::ControlFlow::Continue
            } else {
                glib::ControlFlow::Break
            }
        });
    }

    pub(super) fn check_if_enabled(self: &Rc<Self>) {
        self.pending_update();
        if !self.library.borrow().state.profile.offline
            && self.library.borrow().state.automatic_updates
            && self.snapshot().is_some_and(|state| {
                state
                    .favorites
                    .iter()
                    .any(|e| e.book.key != LOCAL && e.following)
            })
        {
            self.check_following(false);
        }
    }

    pub(in crate::ui) fn pending_update(self: &Rc<Self>) {
        if self.privacy.hidden() {
            return;
        }
        let Some(state) = self.snapshot() else {
            return;
        };
        let Some(id) = self.desk().notification.take() else {
            return;
        };
        if let Some(entry) = state
            .favorites
            .iter()
            .find(|e| e.book.key != LOCAL && e.following && e.book.work().identity() == id)
        {
            self.navigate(Page::Online(entry.book.work()), None);
        } else {
            self.toast(tr("此漫画已从收藏中移除。"));
        }
    }

    fn check_following(self: &Rc<Self>, manual: bool) {
        let Some(shelf) = self.sources.shelf.borrow().clone() else {
            return;
        };
        if self.desk().checking.replace(true) {
            return;
        }
        if matches!(self.nav.borrow().page, Page::List(Section::Updates)) {
            self.refresh_collection();
        }
        let ui = self.clone();
        let folder = ui.library.borrow().state.follow_folder.clone();
        glib::spawn_future_local(async move {
            let target = folder.clone();
            let result = gio::spawn_blocking(move || {
                perform::<Collection>(&shelf, json!({"op":"checkUpdates","folder":target}))
            })
            .await
            .unwrap_or_else(|_| Err("storage".into()));
            ui.desk().checking.set(false);
            if ui.closed.get() {
                return;
            }
            match result {
                Ok(data) => {
                    let old = ui.snapshot();
                    let failures = data.failures;
                    ui.publish(Rc::new(data));
                    if let Some(state) = ui.snapshot() {
                        let notify =
                            ui.library.borrow().state.notify_updates && !ui.privacy.hidden();
                        let mut seen = std::collections::HashSet::new();
                        for entry in state.favorites.iter().filter(|e| {
                            e.updated && e.following && (folder.is_empty() || e.folder == folder)
                        }) {
                            let work = entry.book.work();
                            let id = work.identity();
                            if !seen.insert(id.clone())
                                || !notify
                                || old
                                    .as_ref()
                                    .and_then(|s| s.find(&work))
                                    .is_some_and(|e| e.updated && e.latest == entry.latest)
                            {
                                continue;
                            }
                            if let Some(app) = ui.window.application() {
                                let n = gio::Notification::new(&tr_format!(
                                    "{} 有更新",
                                    "{} 有更新",
                                    "New chapters for {}",
                                    entry.book.title
                                ));
                                n.set_body(Some(&entry.latest));
                                n.set_default_action_and_target_value(
                                    "app.open-update",
                                    Some(&id.to_variant()),
                                );
                                app.send_notification(Some(&id), &n);
                            }
                        }
                        if manual {
                            if failures > 0 {
                                ui.toast(&tr_format!("{failures} 部检查失败，请检查登录和网络后重试。","{failures} 部檢查失敗，請檢查登入和網路後重試。","Unable to check {failures} comics. Check your connection and sign in again."
                                ));
                            } else if seen.is_empty() {
                                ui.toast(tr("没有新的章节"));
                            } else {
                                ui.toast(&tr_format!(
                                    "{} 部漫画有更新",
                                    "{} 部漫畫有更新",
                                    "Updates for {} comics",
                                    seen.len()
                                ));
                            }
                        }
                    }
                }
                Err(code) => {
                    if manual {
                        ui.toast(message(&code));
                    }
                }
            }
            if matches!(
                ui.nav.borrow().page,
                Page::List(Section::Updates | Section::Favorites)
            ) {
                ui.refresh_collection();
            }
        });
    }

    pub(super) fn following(self: &Rc<Self>, body: &gtk::Box, state: &Collection) {
        let updated = group(body, tr("最近更新"));
        let checking = self.desk().checking.get();
        let refresh = gtk::Button::with_label(if checking {
            tr("正在检查…")
        } else {
            tr("检查更新")
        });
        refresh.set_sensitive(!checking);
        let weak = Rc::downgrade(self);
        refresh.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.check_following(true);
            }
        });
        updated.set_header_suffix(Some(&refresh));
        let folder = self.library.borrow().state.follow_folder.clone();
        let all = group(body, tr("收藏中的漫画"));
        let mut options = choices(&[("", tr("全部收藏夹"))]);
        options.extend(state.folders.iter().map(|f| Choice {
            id: f.clone(),
            title: f.clone(),
        }));
        all.add(
            &self.picker(tr("追更收藏夹"), &folder, options, |ui, value| {
                let result = ui
                    .library
                    .borrow_mut()
                    .save(|s| s.follow_folder = value.into());
                if let Err(msg) = result {
                    ui.toast(msg);
                }
                ui.refresh_collection();
            }),
        );
        let mut seen = std::collections::HashSet::new();
        let mut hits = 0;
        for entry in &state.favorites {
            if entry.book.key == LOCAL
                || (!folder.is_empty() && folder != entry.folder)
                || !seen.insert(entry.book.work())
            {
                continue;
            }
            if entry.updated && entry.following {
                hits += 1;
                let book = entry.book.clone();
                let line = self.action(
                    &entry.book.title,
                    &entry.latest,
                    "mail-unread-symbolic",
                    move |ui| ui.navigate(Page::Online(book.work()), None),
                );
                let work = entry.book.work();
                line.add_suffix(&self.tool(
                    "object-select-symbolic",
                    &tr_format!(
                        "标为已读 {}",
                        "標為已讀 {}",
                        "Mark as Read {}",
                        entry.book.title
                    ),
                    move |ui| {
                        ui.edit(json!({"op":"markRead","key":work.key,"id":work.id}));
                    },
                ));
                updated.add(&line);
            }
            let key = entry.book.key.clone();
            let id = entry.book.id.clone();
            let toggle = adw::SwitchRow::builder()
                .title(&entry.book.title)
                .use_markup(false)
                .subtitle(format!("{} · {}", entry.folder, entry.latest))
                .active(entry.following)
                .build();
            name(
                &toggle,
                &tr_format!("追更 {}", "追更 {}", "Track Updates {}", entry.book.title),
            );
            let weak = Rc::downgrade(self);
            toggle.connect_active_notify(move |row| {
                if let Some(ui) = weak.upgrade() {
                    ui.edit(json!({"op":"follow","key":key,"id":id,"enabled":row.is_active()}));
                }
            });
            all.add(&toggle);
        }
        if hits == 0 {
            updated.add(&row(
                tr("暂无新章节"),
                tr("关闭桌面通知后仍可手动检查更新。"),
            ));
        } else {
            updated.set_title(&tr_format!(
                "最近更新 · {hits} 部未读",
                "最近更新 · {hits} 部未讀",
                "Recent Updates · {hits} unread"
            ));
            let action = self.action(
                tr("全部标为已读"),
                tr("仅清除更新标记，保留阅读进度和收藏顺序。"),
                "object-select-symbolic",
                move |ui| ui.edit(json!({"op":"markRead","folder":folder})),
            );
            updated.add(&action);
        }
        if seen.is_empty() {
            all.add(&self.action(
                tr("收藏在线漫画后可在这里追更"),
                tr("前往发现"),
                "find-location-symbolic",
                |ui| ui.select(Section::Explore),
            ));
        }
    }

    pub(in crate::ui) fn collection_pickers(self: &Rc<Self>) -> [adw::ComboRow; 4] {
        let order = adw::ComboRow::builder()
            .title(tr("阅读后调整收藏位置"))
            .model(&gtk::StringList::new(&[
                tr("保持不动"),
                tr("移至开头"),
                tr("移至末尾"),
            ]))
            .build();
        let insert = adw::ComboRow::builder()
            .title(tr("新增收藏的位置"))
            .model(&gtk::StringList::new(&[tr("末尾"), tr("开头")]))
            .build();
        let favorite = adw::ComboRow::builder()
            .title(tr("默认收藏夹"))
            .use_markup(false)
            .build();
        let follow = adw::ComboRow::builder()
            .title(tr("追更收藏夹"))
            .use_markup(false)
            .build();
        let rows = [order, insert, favorite, follow];
        let init = rows.clone();
        let fill = move |ui: &Rc<Ui>, data: &Collection| {
            let lib = ui.library.borrow();
            let [order, insert, favorite, follow] = &init;
            order.set_selected(match data.order.as_str() {
                "first" => 1,
                "last" => 2,
                _ => 0,
            });
            insert.set_selected(u32::from(data.insert == "first"));
            let mut names: Vec<_> = data.folders.iter().map(String::as_str).collect();
            favorite.set_model(Some(&gtk::StringList::new(&names)));
            favorite.set_selected(
                names
                    .iter()
                    .position(|f| *f == lib.state.favorite_folder)
                    .unwrap_or(0) as u32,
            );
            names.insert(0, tr("全部收藏夹"));
            follow.set_model(Some(&gtk::StringList::new(&names)));
            follow.set_selected(
                names
                    .iter()
                    .skip(1)
                    .position(|f| *f == lib.state.follow_folder)
                    .map_or(0, |i| i + 1) as u32,
            );
            for row in &init {
                row.set_sensitive(true);
            }
        };
        if let Some(data) = self.snapshot() {
            fill(self, &data);
        } else {
            for row in &rows {
                row.set_sensitive(false);
            }
            self.change_library(json!({"op":"library"}), fill);
        }
        rows
    }

    pub(in crate::ui) fn save_order(self: &Rc<Self>, index: u32, place: u32) {
        let order = match index {
            1 => "first",
            2 => "last",
            _ => "keep",
        };
        let insert = if place == 1 { "first" } else { "last" };
        if let Some(data) = self.snapshot() {
            if data.order != order {
                self.edit(json!({"op":"order","order":order}));
            }
            if data.insert != insert {
                self.edit(json!({"op":"insert","value":insert}));
            }
        }
    }
}
