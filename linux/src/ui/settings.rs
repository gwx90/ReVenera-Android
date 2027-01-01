use super::*;
use library::{Layout, SHORTCUTS};

impl Ui {
    pub(super) fn settings(self: &Rc<Self>) {
        let page = adw::PreferencesPage::builder().vexpand(true).build();
        self.view.append(&page);
        let reading = adw::PreferencesGroup::builder().title("阅读器").build();
        let auto_hide = adw::SwitchRow::builder()
            .title("自动隐藏工具栏")
            .subtitle("静置后隐藏。移动指针、轻点页面或按 Tab 显示。")
            .active(self.library.borrow().state.auto_hide)
            .build();
        reading.add(&auto_hide);
        page.add(&reading);
        let draft = Rc::new(RefCell::new(self.library.borrow().state.layout.clone()));
        let group = adw::PreferencesGroup::builder()
            .title("首页模块")
            .description("关闭全部模块后，仍可从侧栏进入书库。")
            .build();
        let rows = gtk::ListBox::new();
        rows.set_selection_mode(gtk::SelectionMode::None);
        rows.add_css_class("boxed-list");
        group.add(&rows);
        page.add(&group);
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
            #[weak]
            auto_hide,
            move |_| {
                auto_hide.set_active(true);
                draft.replace(Layout::default());
                edit_rows(&rows, &draft);
            }
        ));
        save.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            #[weak]
            auto_hide,
            move |_| {
                let result = ui.library.borrow_mut().save(|s| {
                    s.layout = draft.borrow().clone();
                    s.auto_hide = auto_hide.is_active();
                });
                match result {
                    Ok(()) => {
                        ui.back();
                        ui.toast("已保存偏好设置");
                    }
                    Err(msg) => ui.warn(msg, false),
                }
            }
        ));
        buttons.append(&reset);
        buttons.append(&gtk::Box::builder().hexpand(true).build());
        buttons.append(&cancel);
        buttons.append(&save);
        buttons.set_margin_top(12);
        group.add(&buttons);
        let help = adw::PreferencesGroup::new();
        let shortcuts = adw::ExpanderRow::builder().title("键盘快捷键").build();
        shortcuts.add_prefix(&gtk::Image::from_icon_name("input-keyboard-symbolic"));
        for (action, binding) in [
            ("导入漫画", "<Control>o"),
            ("搜索", "<Control>f"),
            ("切换侧栏", "F9"),
            ("设置", "<Control>comma"),
            ("收藏或取消收藏", "<Control>d"),
            ("返回", "<Alt>Left"),
            ("全屏阅读", "F11"),
            ("显示或隐藏工具栏", "space"),
            ("上一页", "Left"),
            ("下一页", "Right"),
            ("放大", "plus"),
            ("适应窗口", "0"),
        ] {
            let row = adw::ActionRow::builder().title(action).build();
            row.add_suffix(&gtk::ShortcutLabel::new(binding));
            shortcuts.add_row(&row);
        }
        help.add(&shortcuts);
        page.add(&help);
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
        let row = adw::SwitchRow::builder()
            .title(title)
            .active(!layout.hidden.contains(&key))
            .build();
        row.connect_active_notify(glib::clone!(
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
        row.add_prefix(&movement);
        rows.append(&row);
    }
}
