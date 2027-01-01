//! The cover sits above the toast overlay. A locked window never starts a
//! reader or handles a keyboard accelerator before authentication succeeds.
use super::*;
use crate::preferences::Guard;
use std::path::PathBuf;

pub(super) struct Privacy {
    stack: gtk::Stack,
    path: PathBuf,
    guard: RefCell<Guard>,
    hidden: Cell<bool>,
    busy: Cell<bool>,
    started: Cell<bool>,
    input: gtk::PasswordEntry,
    unlock: gtk::Button,
    status: adw::StatusPage,
}

impl Privacy {
    pub(super) fn new(window: &adw::ApplicationWindow, content: &adw::ToastOverlay) -> Self {
        let path = glib::user_data_dir().join(crate::ID).join("AppLock");
        let guard = Guard::read(&path);
        let stack = gtk::Stack::builder()
            .transition_type(gtk::StackTransitionType::None)
            .build();
        let status = adw::StatusPage::builder()
            .title("ReVenera")
            .icon_name("system-lock-screen-symbolic")
            .build();
        let input = gtk::PasswordEntry::builder()
            .placeholder_text(tr("应用密码"))
            .show_peek_icon(true)
            .build();
        name(&input, tr("应用密码"));
        let unlock = gtk::Button::builder()
            .css_classes(["suggested-action", "pill"])
            .label(tr("解锁"))
            .halign(gtk::Align::Center)
            .build();
        let form = gtk::Box::new(Vertical, 12);
        form.append(&input);
        form.append(&unlock);
        status.set_child(Some(
            &adw::Clamp::builder().child(&form).maximum_size(300).build(),
        ));
        let curtain = adw::ToolbarView::new();
        curtain.add_top_bar(&adw::HeaderBar::new());
        curtain.set_content(Some(&status));
        stack.add_named(&curtain, Some("curtain"));
        stack.add_named(content, Some("content"));
        window.set_content(Some(&stack));
        Self {
            stack,
            path,
            guard: RefCell::new(guard),
            hidden: Cell::new(false),
            busy: Cell::new(false),
            started: Cell::new(false),
            input,
            unlock,
            status,
        }
    }
    pub(super) fn hidden(&self) -> bool {
        self.hidden.get()
    }
    pub(super) fn enabled(&self) -> bool {
        self.guard.borrow().enabled()
    }
}

impl Ui {
    pub(super) fn start_privacy(self: &Rc<Self>) {
        self.privacy.unlock.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.verify()
        ));
        self.privacy.input.connect_activate(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.verify()
        ));
        self.window.connect_is_active_notify(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |win| {
                if win.is_active() {
                    if ui.privacy.hidden() && !ui.privacy.enabled() {
                        ui.uncover();
                    }
                } else if ui.privacy.enabled() || ui.library.borrow().state.profile.conceal {
                    ui.cover_window();
                }
            }
        ));
        self.window.connect_visible_dialog_notify(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |win| {
                if ui.privacy.hidden() {
                    if let Some(d) = win.visible_dialog() {
                        d.force_close();
                    }
                }
            }
        ));
        if self.privacy.enabled() {
            self.cover_window()
        } else {
            self.uncover()
        }
    }

    pub(super) fn cover_window(&self) {
        let p = &self.privacy;
        p.hidden.set(true);
        p.input.set_text("");
        let enabled = p.enabled();
        let invalid = matches!(*p.guard.borrow(), Guard::Invalid);
        p.input.set_visible(enabled && !invalid);
        p.unlock.set_visible(enabled && !invalid);
        p.status.set_description(Some(if invalid {
            tr("无法读取本机应用锁。请恢复原来的应用锁文件。")
        } else if enabled {
            tr("输入应用密码以继续。")
        } else {
            tr("窗口内容已隐藏")
        }));
        if let Some(menu) = self.menu.upgrade() {
            menu.popdown();
        }
        if let Some(d) = self.window.visible_dialog() {
            d.force_close();
        }
        p.stack.set_visible_child_name("curtain");
        if enabled {
            p.input.grab_focus();
        }
    }

    fn uncover(self: &Rc<Self>) {
        let p = &self.privacy;
        p.input.set_text("");
        p.hidden.set(false);
        p.stack.set_visible_child_name("content");
        if !p.started.replace(true) {
            self.refresh();
            self.start_collection();
        }
        self.pending_update();
        self.pending_backup();
    }

    fn verify(self: &Rc<Self>) {
        let p = &self.privacy;
        if !p.enabled() || p.busy.replace(true) {
            return;
        }
        let password = p.input.text().to_string();
        p.input.set_text("");
        p.unlock.set_sensitive(false);
        let guard = p.guard.borrow().clone();
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let ok = gio::spawn_blocking(move || guard.accepts(&password))
                .await
                .unwrap_or(false);
            let p = &ui.privacy;
            p.busy.set(false);
            p.unlock.set_sensitive(true);
            if ok && ui.window.is_active() {
                ui.uncover()
            } else {
                p.status
                    .set_description(Some(tr("未解锁，请检查密码后重试。")));
                p.input.grab_focus();
            }
        });
    }

    pub(super) fn password_settings(self: &Rc<Self>, disable: bool) {
        let rows = gtk::ListBox::builder()
            .selection_mode(gtk::SelectionMode::None)
            .css_classes(["boxed-list"])
            .build();
        let current = adw::PasswordEntryRow::builder()
            .title(tr("当前密码"))
            .build();
        if self.privacy.enabled() {
            rows.append(&current);
        }
        let new = adw::PasswordEntryRow::builder()
            .title(tr("新密码（至少 8 个字符）"))
            .build();
        let confirm = adw::PasswordEntryRow::builder()
            .title(tr("再次输入新密码"))
            .activates_default(true)
            .build();
        if !disable {
            rows.append(&new);
            rows.append(&confirm);
        }
        let d = adw::AlertDialog::builder()
            .heading(if disable {
                tr("关闭应用锁？")
            } else {
                tr("设置应用密码")
            })
            .body(tr(
                "启动或切回应用时验证本机密码。应用锁只遮盖界面，书库文件未加密。请妥善保管密码。",
            ))
            .extra_child(&rows)
            .close_response("cancel")
            .default_response("apply")
            .build();
        d.add_response("cancel", tr("取消"));
        d.add_response(
            "apply",
            if disable {
                tr("关闭应用锁")
            } else {
                tr("设置密码")
            },
        );
        d.set_response_appearance(
            "apply",
            if disable {
                adw::ResponseAppearance::Destructive
            } else {
                adw::ResponseAppearance::Suggested
            },
        );
        if self.privacy.enabled() {
            d.set_focus(Some(&current));
        } else {
            d.set_focus(Some(&new));
        }
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await != "apply"
                || ui.closed.get()
                || ui.privacy.hidden()
            {
                return;
            }
            if !disable && (new.text().is_empty() || new.text() != confirm.text()) {
                ui.toast(tr("请两次输入相同的密码。"));
                return;
            }
            if ui.privacy.busy.replace(true) {
                return;
            }
            let (old, next) = (current.text().to_string(), new.text().to_string());
            current.set_text("");
            new.set_text("");
            confirm.set_text("");
            let file = ui.privacy.path.clone();
            let result = gio::spawn_blocking(move || Guard::change(&file, &old, &next)).await;
            ui.privacy.busy.set(false);
            match result {
                Ok(Ok(guard)) => {
                    ui.privacy.guard.replace(guard);
                    if ui.privacy.enabled() && !ui.window.is_active() {
                        ui.cover_window();
                    }
                    ui.toast(if disable {
                        tr("已关闭应用锁")
                    } else {
                        tr("已设置应用锁。按 Ctrl+L 立即锁定。")
                    });
                }
                Ok(Err(msg)) => ui.toast(msg),
                Err(_) => ui.toast(tr("无法更改应用密码。")),
            }
        });
    }
}
