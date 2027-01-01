use super::*;
use library::{Layout, SHORTCUTS};

impl Ui {
    pub(super) fn settings(self: &Rc<Self>, body: &gtk::Box) {
        let draft = Rc::new(RefCell::new(self.library.borrow().state.layout.clone()));
        let group = adw::PreferencesGroup::builder()
            .title("首页模块")
            .description("调整显示顺序与可见性。关闭全部模块后，仍可从侧栏进入书库。")
            .build();
        let rows = gtk::ListBox::new();
        rows.set_selection_mode(gtk::SelectionMode::None);
        rows.add_css_class("boxed-list");
        group.add(&rows);
        body.append(&group);
        edit_rows(&rows, &draft);
        let buttons = gtk::Box::new(Horizontal, 6);
        let reset = gtk::Button::with_label("恢复默认");
        let cancel = gtk::Button::builder()
            .label("取消")
            .action_name("win.back")
            .build();
        let save = gtk::Button::with_label("保存");
        save.add_css_class("suggested-action");
        save.set_sensitive(!self.library.borrow().read_only);
        reset.connect_clicked(glib::clone!(
            #[strong]
            draft,
            #[weak]
            rows,
            move |_| {
                draft.replace(Layout::default());
                edit_rows(&rows, &draft);
            }
        ));
        save.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| {
                let result = ui
                    .library
                    .borrow_mut()
                    .save(|s| s.layout = draft.borrow().clone());
                match result {
                    Ok(()) => {
                        ui.back();
                        ui.toast("已保存首页布局");
                    }
                    Err(msg) => ui.warn(msg, false),
                }
            }
        ));
        buttons.append(&reset);
        buttons.append(&gtk::Box::builder().hexpand(true).build());
        buttons.append(&cancel);
        buttons.append(&save);
        body.append(&buttons);
        let help = adw::PreferencesGroup::builder().title("键盘快捷键").build();
        for (action, binding) in [
            ("导入漫画", "Ctrl + O"),
            ("搜索", "Ctrl + F"),
            ("切换侧栏", "F9"),
            ("设置", "Ctrl + ,"),
            ("收藏或取消收藏", "Ctrl + D"),
            ("返回", "Esc  /  Alt + ←"),
            ("翻页", "←  /  →"),
            ("放大或适应窗口", "+  /  0"),
        ] {
            let row = adw::ActionRow::builder().title(action).build();
            row.add_suffix(&label(binding, "dim-label"));
            help.add(&row);
        }
        body.append(&help);
    }
}

fn edit_rows(rows: &gtk::ListBox, draft: &Rc<RefCell<Layout>>) {
    while let Some(row) = rows.first_child() {
        rows.remove(&row);
    }
    let layout = draft.borrow();
    for (index, key) in layout.order.iter().cloned().enumerate() {
        let title = if key == SHORTCUTS {
            "快捷入口"
        } else {
            "最近阅读"
        };
        let row = adw::ActionRow::builder().title(title).build();
        let check = gtk::Switch::builder()
            .active(!layout.hidden.contains(&key))
            .valign(gtk::Align::Center)
            .build();
        name(&check, title);
        check.connect_active_notify(glib::clone!(
            #[strong]
            draft,
            move |toggle| {
                if toggle.is_active() {
                    draft.borrow_mut().hidden.remove(&key);
                } else {
                    draft.borrow_mut().hidden.insert(key.clone());
                }
            }
        ));
        let (icon, action) = if index == 0 {
            ("go-down-symbolic", "下移")
        } else {
            ("go-up-symbolic", "上移")
        };
        let movement = icon_button(icon, &format!("{action}{title}"));
        movement.add_css_class("flat");
        movement.set_valign(gtk::Align::Center);
        movement.connect_clicked(glib::clone!(
            #[weak]
            rows,
            #[strong]
            draft,
            move |_| {
                draft.borrow_mut().order.reverse();
                edit_rows(&rows, &draft);
                if let Some(row) = rows.row_at_index(1 - index as i32) {
                    row.grab_focus();
                }
            }
        ));
        row.add_suffix(&movement);
        row.add_suffix(&check);
        row.set_activatable_widget(Some(&check));
        rows.append(&row);
    }
}
