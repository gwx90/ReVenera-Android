use super::*;

impl Ui {
    pub(super) fn management_buttons(self: &Rc<Self>, center: &gtk::Box, book: &str) {
        let actions = gtk::Box::new(Horizontal, 6);
        actions.set_halign(gtk::Align::Center);
        for (delete, title) in [(false, "清除阅读记录"), (true, "删除书库副本")] {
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
        let button = gtk::Button::with_label("清空阅读历史");
        button.set_halign(gtk::Align::End);
        button.set_sensitive(!self.library.borrow().read_only);
        button.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.confirm_removal(None, false)
        ));
        body.append(&button);
    }

    pub(super) fn confirm_removal(self: &Rc<Self>, book: Option<&str>, delete: bool) {
        let (heading, body, confirm) = match (book, delete) {
            (Some(name), true) => (
                "删除书库副本？",
                format!(
                    "将删除「{name}」的书库副本、收藏和阅读记录。外部原件会保留。此操作无法撤销。"
                ),
                "删除副本",
            ),
            (Some(name), false) => (
                "清除阅读记录？",
                format!("将清除「{name}」的历史和阅读进度。收藏、书库副本和外部原件会保留。"),
                "清除记录",
            ),
            (None, _) => (
                "清空阅读历史？",
                "将清除全部历史和阅读进度。收藏、书库副本和外部原件会保留。".into(),
                "清空历史",
            ),
        };
        let dialog = adw::AlertDialog::builder()
            .heading(heading)
            .body(body)
            .close_response("cancel")
            .default_response("cancel")
            .build();
        dialog.add_response("cancel", "取消");
        dialog.add_response("confirm", confirm);
        dialog.set_response_appearance("confirm", adw::ResponseAppearance::Destructive);
        let id = book.map(String::from);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await != "confirm" || ui.closed.get() {
                return;
            }
            let result = match &id {
                Some(book) if delete => ui.library.borrow_mut().remove(book),
                _ => ui.library.borrow_mut().forget(id.as_deref()),
            };
            if let Err(msg) = result {
                ui.warn(msg, false);
                return;
            }
            // Going Back must not resurrect progress or reopen a deleted copy.
            let mut nav = ui.nav.borrow_mut();
            nav.history.retain(|place| match &place.page {
                Page::Details(book) => !delete || id.as_ref() != Some(book),
                Page::Reading(book, _) => id.as_ref().is_some_and(|id| id != book),
                _ => true,
            });
            if delete && matches!(&nav.page, Page::Details(book) if Some(book) == id.as_ref()) {
                nav.back();
            }
            drop(nav);
            ui.refresh();
            ui.toast(if delete {
                "已删除书库副本"
            } else {
                "已清除阅读记录"
            });
        });
    }
}

impl Ui {
    pub(super) fn edit_title(self: &Rc<Self>, book: &str) {
        let input = adw::EntryRow::builder()
            .title("书名")
            .text(self.library.borrow().display_name(book))
            .activates_default(true)
            .build();
        let list = gtk::ListBox::new();
        list.add_css_class("boxed-list");
        list.set_selection_mode(gtk::SelectionMode::None);
        list.append(&input);
        let dialog = adw::AlertDialog::builder()
            .heading("编辑书名")
            .body(format!(
                "仅更改书库中的显示名称。文件「{book}」和阅读进度会保留。"
            ))
            .extra_child(&list)
            .close_response("cancel")
            .default_response("save")
            .build();
        dialog.add_response("cancel", "取消");
        dialog.add_response("save", "保存书名");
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
                    ui.toast("已更新书名");
                }
                Err(msg) => ui.warn(msg, false),
            }
        });
    }
}
