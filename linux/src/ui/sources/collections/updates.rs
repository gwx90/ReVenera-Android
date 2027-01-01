use super::*;
use std::time::Duration;

impl Ui {
    pub(super) fn install_update_actions(self: &Rc<Self>) {
        if let Some(app) = self.window.application() {
            let action = gio::SimpleAction::new("open-update", Some(glib::VariantTy::STRING));
            let weak = Rc::downgrade(self);
            action.connect_activate(move |_, value| {
                let Some(ui) = weak.upgrade() else { return };
                let Some(id) = value.and_then(|v| v.str()) else {
                    return;
                };
                ui.window.present();
                ui.desk().notification.replace(Some(id.to_owned()));
                ui.open_notification();
            });
            app.add_action(&action);
        }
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
        self.open_notification();
        if self.library.borrow().state.automatic_updates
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

    fn open_notification(self: &Rc<Self>) {
        let Some(state) = self.snapshot() else {
            return;
        };
        let Some(id) = self.desk().notification.take() else {
            return;
        };
        if let Some(entry) = state
            .favorites
            .iter()
            .find(|e| e.book.key != LOCAL && e.book.work().identity() == id)
        {
            self.navigate(Page::Online(entry.book.work()), None);
        } else {
            self.toast("此漫画已从收藏中移除。");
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
        glib::spawn_future_local(async move {
            let result = gio::spawn_blocking(move || {
                perform::<Collection>(&shelf, json!({"op":"checkUpdates"}))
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
                    ui.publish(data);
                    if let Some(state) = ui.snapshot() {
                        let notify = ui.library.borrow().state.notify_updates;
                        let mut seen = std::collections::HashSet::new();
                        for entry in state.favorites.iter().filter(|e| e.updated && e.following) {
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
                                let n =
                                    gio::Notification::new(&format!("{} 有更新", entry.book.title));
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
                                ui.toast(&format!(
                                    "{failures} 部检查失败，请检查登录和网络后重试。"
                                ));
                            } else if seen.is_empty() {
                                ui.toast("没有新的章节");
                            } else {
                                ui.toast(&format!("{} 部漫画有更新", seen.len()));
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
        let updated = group(body, "最近更新");
        let checking = self.desk().checking.get();
        let refresh = gtk::Button::with_label(if checking {
            "正在检查…"
        } else {
            "检查更新"
        });
        refresh.set_sensitive(!checking);
        let weak = Rc::downgrade(self);
        refresh.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.check_following(true);
            }
        });
        updated.set_header_suffix(Some(&refresh));
        let all = group(body, "收藏中的漫画");
        let mut seen = std::collections::HashSet::new();
        let mut hits = 0;
        for entry in &state.favorites {
            if entry.book.key == LOCAL || !seen.insert(entry.book.work()) {
                continue;
            }
            if entry.updated && entry.following {
                hits += 1;
                let book = entry.book.clone();
                updated.add(&self.action(
                    &entry.book.title,
                    &entry.latest,
                    "mail-unread-symbolic",
                    move |ui| ui.navigate(Page::Online(book.work()), None),
                ));
            }
            let key = entry.book.key.clone();
            let id = entry.book.id.clone();
            let toggle = adw::SwitchRow::builder()
                .title(&entry.book.title)
                .use_markup(false)
                .subtitle(format!("{} · {}", entry.folder, entry.latest))
                .active(entry.following)
                .build();
            name(&toggle, &format!("追更 {}", entry.book.title));
            let weak = Rc::downgrade(self);
            toggle.connect_active_notify(move |row| {
                if let Some(ui) = weak.upgrade() {
                    ui.edit(json!({"op":"follow","key":key,"id":id,"enabled":row.is_active()}));
                }
            });
            all.add(&toggle);
        }
        if hits == 0 {
            updated.add(&row("暂无新章节", "关闭桌面通知后仍可手动检查更新。"));
        }
        if seen.is_empty() {
            all.add(&self.action(
                "收藏在线漫画后可在这里追更",
                "前往发现",
                "find-location-symbolic",
                |ui| ui.select(Section::Explore),
            ));
        }
    }

    pub(in crate::ui) fn order_picker(self: &Rc<Self>) -> adw::ComboRow {
        let selected = self.snapshot().map_or(0, |s| match s.order.as_str() {
            "first" => 1,
            "last" => 2,
            _ => 0,
        });
        let row = adw::ComboRow::builder()
            .title("阅读后调整收藏位置")
            .model(&gtk::StringList::new(&["保持不动", "移至开头", "移至末尾"]))
            .selected(selected)
            .build();
        if self.snapshot().is_none() {
            row.set_sensitive(false);
            let weak = row.downgrade();
            self.change_library(json!({"op":"library"}), move |_, data| {
                if let Some(row) = weak.upgrade() {
                    row.set_selected(match data.order.as_str() {
                        "first" => 1,
                        "last" => 2,
                        _ => 0,
                    });
                    row.set_sensitive(true);
                }
            });
        }
        row
    }

    pub(in crate::ui) fn save_order(self: &Rc<Self>, index: u32) {
        let order = match index {
            1 => "first",
            2 => "last",
            _ => "keep",
        };
        if self.snapshot().is_some_and(|s| s.order != order) {
            self.edit(json!({"op":"order","order":order}));
        }
    }
}
