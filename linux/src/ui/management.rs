use super::*;

impl Ui {
    pub(super) fn management_buttons(self: &Rc<Self>, center: &gtk::Box, book: &str) {
        let actions = gtk::Box::new(Horizontal, 6);
        actions.set_halign(gtk::Align::Center);
        for (delete, title) in [(false, tr("清除阅读记录")), (true, tr("删除书库副本"))]
        {
            let lib = self.library.borrow();
            if !delete && !lib.state.pages.contains_key(book) {
                continue;
            }
            let action = gtk::Button::with_label(title);
            action.add_css_class("flat");
            action.set_sensitive(!lib.read_only);
            let id = book.to_owned();
            action.connect_clicked(glib::clone!(
                #[weak(rename_to=ui)]
                self,
                move |_| ui.confirm_removal(Some(&id), delete)
            ));
            actions.append(&action);
        }
        center.append(&actions);
    }

    pub(super) fn history_button(self: &Rc<Self>, body: &gtk::Box) {
        let actions = gtk::Box::new(Horizontal, 6);
        actions.set_halign(gtk::Align::End);
        actions.set_sensitive(!self.library.borrow().read_only);
        let select = gtk::Button::with_label(tr("选择记录"));
        select.set_sensitive(!self.library.borrow().recent().is_empty());
        select.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.select_history()
        ));
        actions.append(&select);
        let button = gtk::Button::with_label(tr("清空阅读历史"));
        button.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.confirm_removal(None, false)
        ));
        actions.append(&button);
        body.append(&actions);
    }

    fn select_history(self: &Rc<Self>) {
        let lib = self.library.borrow();
        let ids = lib.recent();
        let list = gtk::ListBox::new();
        list.add_css_class("boxed-list");
        list.set_selection_mode(gtk::SelectionMode::Multiple);
        name(&list, tr("选择要清除的阅读记录"));
        let mut checks = Vec::new();
        let caption = self.history_captions();
        for id in &ids {
            let (title, id) = caption(id);
            let info = gtk::Box::new(Vertical, 3);
            info.append(&label(&title, "heading"));
            info.append(&label(&id, "dim-label"));
            let check = gtk::CheckButton::new();
            check.set_child(Some(&info));
            name(
                &check,
                &tr_format!(
                    "选择 {title}，{id}",
                    "選擇 {title}，{id}",
                    "Select {title}, {id}"
                ),
            );
            pad(&check, 8);
            // Focus the checkbox directly. Focusing a selectable GtkListBoxRow
            // also selects it, which must not happen while tabbing through titles.
            let row = gtk::ListBoxRow::builder().focusable(false).build();
            row.set_child(Some(&check));
            list.append(&row);
            check.connect_toggled(glib::clone!(
                #[weak]
                list,
                #[weak]
                row,
                move |check| {
                    if row.is_selected() != check.is_active() {
                        if check.is_active() {
                            list.select_row(Some(&row));
                        } else {
                            list.unselect_row(&row);
                        }
                    }
                }
            ));
            checks.push(check);
        }
        let scrolling = gtk::ScrolledWindow::builder()
            .min_content_height(120)
            .max_content_height(288)
            .propagate_natural_height(true)
            .hscrollbar_policy(gtk::PolicyType::Never)
            .child(&list)
            .build();
        let dialog = adw::AlertDialog::builder()
            .heading(tr("选择阅读记录"))
            .body(tr(
                "将清除所选漫画的历史、进度和打开次数。收藏、书库副本和外部原件会保留。",
            ))
            .extra_child(&scrolling)
            .close_response("cancel")
            .default_response("cancel")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("confirm", tr("清除所选记录"));
        dialog.set_response_appearance("confirm", adw::ResponseAppearance::Destructive);
        dialog.set_response_enabled("confirm", false);
        list.connect_selected_rows_changed(glib::clone!(
            #[weak]
            dialog,
            move |list| {
                // Keep keyboard range selection and checkboxes in sync.
                for (i, check) in checks.iter().enumerate() {
                    check.set_active(
                        list.row_at_index(i as i32)
                            .is_some_and(|row| row.is_selected()),
                    );
                }
                dialog.set_response_enabled("confirm", !list.selected_rows().is_empty());
            }
        ));
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await == "confirm" && !ui.closed.get() {
                let selected: std::collections::BTreeSet<&str> = list
                    .selected_rows()
                    .iter()
                    .map(|row| ids[row.index() as usize].as_str())
                    .collect();
                ui.forget(|id| selected.contains(id));
            }
        });
    }

    fn forget(self: &Rc<Self>, selected: impl Fn(&str) -> bool) {
        let result = self.library.borrow_mut().forget(&selected);
        if let Err(msg) = result {
            self.warn(msg, false);
            return;
        }
        self.nav
            .borrow_mut()
            .history
            .retain(|place| match &place.page {
                Page::Reading(book, _) => !selected(book),
                Page::OnlineRead(reading) => {
                    !selected(&reading.work.identity()) && !selected(&reading.work.legacy())
                }
                _ => true,
            });
        self.refresh();
        self.toast(tr("已清除阅读记录"));
    }

    pub(super) fn confirm_removal(self: &Rc<Self>, book: Option<&str>, delete: bool) {
        let (heading, body, confirm) = match (book, delete) {
            (Some(name), true) => (
                tr("删除书库副本？"),
                tr_format!("将删除「{name}」的书库副本、收藏、图片书签和阅读记录。外部原件会保留。此操作无法撤销。","將刪除「{name}」的書庫副本、收藏、圖片書簽和閱讀記錄。外部原件會保留。此操作無法撤銷。","Delete the library copy of “{name}”, favorites, bookmarks and reading history. External originals will be kept. This cannot be undone."
                ),
                tr("删除副本"),
            ),
            (Some(name), false) => (
                tr("清除阅读记录？"),
                tr_format!("将清除「{name}」的历史和阅读进度。收藏、书库副本和外部原件会保留。","將清除「{name}」的歷史和閱讀進度。收藏、書庫副本和外部原件會保留。","Clear history and progress for “{name}”. Favorites, local copies and external originals will be kept."),
                tr("清除记录"),
            ),
            (None, _) => (
                tr("清空阅读历史？"),
                tr("可只清除未收藏漫画的历史和章节进度，也可清空全部记录。收藏、书库副本和外部原件会保留。").into(),
                tr("清空历史"),
            ),
        };
        let dialog = adw::AlertDialog::builder()
            .heading(heading)
            .body(body)
            .close_response("cancel")
            .default_response("cancel")
            .build();
        dialog.add_response("cancel", tr("取消"));
        if book.is_none() {
            dialog.add_response("unstarred", tr("只清未收藏"));
            dialog.set_response_appearance("unstarred", adw::ResponseAppearance::Destructive);
        }
        dialog.add_response("confirm", confirm);
        dialog.set_response_appearance("confirm", adw::ResponseAppearance::Destructive);
        let id = book.map(String::from);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let choice = dialog.choose_future(Some(&ui.window)).await;
            if ui.closed.get() {
                return;
            }
            if choice == "unstarred" {
                if let Some(keep) = ui.favorite_history() {
                    ui.forget(|id| !keep.contains(id));
                } else {
                    ui.warn(tr("收藏尚未就绪，未清除阅读记录。请稍后重试。"), false);
                }
                return;
            }
            if choice != "confirm" {
                return;
            }
            if !delete {
                ui.forget(|book| id.as_deref().is_none_or(|chosen| chosen == book));
                return;
            }
            let Some(id) = id else { return };
            if let Err(msg) = ui.library.borrow_mut().remove(&id) {
                ui.warn(msg, false);
                return;
            }
            ui.forget_local(&id);
            // Going Back must not reopen a deleted copy.
            let mut nav = ui.nav.borrow_mut();
            nav.history.retain(|place| {
                !matches!(&place.page, Page::Details(book) | Page::Reading(book, _) if *book == id)
            });
            if matches!(&nav.page, Page::Details(book) if *book == id) {
                nav.back();
            }
            drop(nav);
            ui.refresh();
            ui.toast(tr("已删除书库副本"));
        });
    }
}

impl Ui {
    pub(super) fn edit_title(self: &Rc<Self>, book: &str) {
        let input = adw::EntryRow::builder()
            .title(tr("书名"))
            .text(self.library.borrow().display_name(book))
            .activates_default(true)
            .build();
        let list = gtk::ListBox::new();
        list.add_css_class("boxed-list");
        list.set_selection_mode(gtk::SelectionMode::None);
        list.append(&input);
        let dialog = adw::AlertDialog::builder()
            .heading(tr("编辑书名"))
            .body(tr_format!("仅更改书库中的显示名称。文件「{book}」和阅读进度会保留。","僅更改書庫中的顯示名稱。檔案「{book}」和閱讀進度會保留。","Only the display name changes. The file “{book}” and reading progress will be kept."
            ))
            .extra_child(&list)
            .close_response("cancel")
            .default_response("save")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("save", tr("保存书名"));
        dialog.set_response_appearance("save", adw::ResponseAppearance::Suggested);
        dialog.set_focus(Some(&input));
        input.select_region(0, -1);
        input.connect_changed(glib::clone!(
            #[weak]
            dialog,
            move |entry| dialog.set_response_enabled("save", library::valid_title(&entry.text()))
        ));
        let ui = self.clone();
        let id = book.to_owned();
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await != "save" || ui.closed.get() {
                return;
            }
            let result = ui.library.borrow_mut().rename(&id, &input.text());
            match result {
                Ok(()) => {
                    ui.refresh();
                    ui.toast(tr("已更新书名"));
                }
                Err(msg) => ui.warn(msg, false),
            }
        });
    }
}
