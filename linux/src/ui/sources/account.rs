use super::*;
use url::Url;

fn https(raw: &str) -> Option<Url> {
    let url = Url::parse(raw).ok()?;
    (url.scheme() == "https"
        && url.host().is_some()
        && url.username().is_empty()
        && url.password().is_none())
    .then_some(url)
}

impl Ui {
    pub(super) fn account_group(self: &Rc<Self>, body: &gtk::Box, s: &Source, persistent: bool) {
        let account = group(body, tr("账号"));
        if s.logged {
            let request = s.scoped(json!({"op":"logout"}));
            let state = if persistent {
                tr("已登录")
            } else {
                tr("已登录 · 仅本次运行有效")
            };
            account.add(&self.action(
                tr("退出登录"),
                state,
                "system-log-out-symbolic",
                move |ui| {
                    ui.confirm_source(
                        tr("退出登录？"),
                        tr("将清除此漫画源的登录信息。"),
                        tr("确认退出"),
                        request.clone(),
                    );
                },
            ));
            if s.enabled
                && (s.login
                    || !s.cookies.is_empty()
                    || (!self.library.borrow().state.profile.offline
                        && https(&s.website).is_some()))
            {
                let change = group(body, tr("切换账号"));
                change.set_description(Some(tr("登录成功后才会替换当前账号。")));
                self.login_actions(&change, s, persistent);
            }
        } else {
            self.login_actions(&account, s, persistent);
        }
    }

    pub(super) fn login_actions(
        self: &Rc<Self>,
        account: &adw::PreferencesGroup,
        s: &Source,
        persistent: bool,
    ) {
        let storage = if persistent {
            tr("登录信息由系统密钥环保护。")
        } else {
            tr("系统密钥环不可用，登录仅在本次运行有效。")
        };
        if s.login {
            let source = s.clone();
            account.add(&self.action(
                tr("账号登录"),
                storage,
                "avatar-default-symbolic",
                move |ui| {
                    let mut request = source.scoped(json!({"op":"login"}));
                    ui.source_form(
                        tr("账号登录"),
                        &format!("{} · {}\n{storage}", source.name, source.key),
                        tr("登录"),
                        &[(tr("账号"), false), (tr("密码"), true)],
                        move |ui, values| {
                            request["username"] = json!(values[0]);
                            request["password"] = json!(values[1]);
                            ui.change(request);
                        },
                    );
                },
            ));
        }
        if !s.cookies.is_empty() {
            let source = s.clone();
            account.add(&self.action(
                tr("用 Cookie 登录"),
                storage,
                "dialog-password-symbolic",
                move |ui| {
                    let mut request = source.scoped(json!({"op":"cookies"}));
                    let fields: Vec<_> = source
                        .cookies
                        .iter()
                        .map(|name| (name.as_str(), true))
                        .collect();
                    ui.source_form(
                        tr("用 Cookie 登录"),
                        &format!("{} · {}\n{storage}", source.name, source.key),
                        tr("登录"),
                        &fields,
                        move |ui, values| {
                            request["values"] = json!(values);
                            ui.change(request);
                        },
                    );
                },
            ));
        }
        if self.library.borrow().state.profile.offline {
            return;
        }
        if let Some(url) = https(&s.website) {
            let source = s.clone();
            account.add(&self.action(
                tr("网页登录"),
                &format!("{}\n{storage}", url.origin().ascii_serialization()),
                "web-browser-symbolic",
                move |ui| {
                    ui.web_login(source.clone(), url.clone());
                },
            ));
        } else if !s.login && s.cookies.is_empty() {
            account.add(&row(tr("此漫画源没有提供登录方式"), ""));
        }
        if let Some(url) = https(&s.register) {
            account.add(&self.action(
                tr("注册账号"),
                &tr_format!(
                    "在浏览器中打开 {}",
                    "在瀏覽器中打開 {}",
                    "Open {} in your browser",
                    url.origin().ascii_serialization()
                ),
                "web-browser-symbolic",
                move |ui| {
                    let launcher = gtk::UriLauncher::new(url.as_str());
                    let weak = Rc::downgrade(ui);
                    launcher.launch(Some(&ui.window), gio::Cancellable::NONE, move |result| {
                        if let (Some(ui), Err(_)) = (weak.upgrade(), result) {
                            ui.warn(tr("无法打开浏览器。"), false);
                        }
                    });
                },
            ));
        }
    }

    pub(super) fn source_form(
        self: &Rc<Self>,
        heading: &str,
        body: &str,
        submit: &str,
        fields: &[(&str, bool)],
        done: impl FnOnce(&Rc<Self>, Vec<String>) + 'static,
    ) {
        let list = gtk::ListBox::builder()
            .selection_mode(gtk::SelectionMode::None)
            .css_classes(["boxed-list"])
            .build();
        let dialog = adw::AlertDialog::builder()
            .heading(heading)
            .body(body)
            .body_use_markup(false)
            .extra_child(&list)
            .close_response("cancel")
            .default_response("accept")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("accept", submit);
        dialog.set_response_appearance("accept", adw::ResponseAppearance::Suggested);
        let mut entries = vec![];
        for (index, (label, private)) in fields.iter().enumerate() {
            let entry: adw::EntryRow = if *private {
                adw::PasswordEntryRow::new().upcast()
            } else {
                adw::EntryRow::new()
            };
            entry.set_use_markup(false);
            entry.set_title(label);
            entry.set_activates_default(index + 1 == fields.len());
            list.append(&entry);
            if index == 0 {
                dialog.set_focus(Some(&entry));
            }
            entries.push(entry);
        }
        let ui = self.clone();
        let generation = self.generation.get();
        glib::spawn_future_local(async move {
            let response = dialog.choose_future(Some(&ui.window)).await;
            if response != "accept" || ui.closed.get() || generation != ui.generation.get() {
                return;
            }
            let values = entries
                .iter()
                .map(|entry| {
                    let text = entry.text().to_string();
                    entry.set_text("");
                    text
                })
                .collect();
            done(&ui, values);
        });
    }

    // A separate WebKitGTK process gets one URL via stdin. The only return
    // channel is the user-approved, same-origin result on its private pipe.
    fn web_login(self: &Rc<Self>, source: Source, url: Url) {
        let flags = gio::SubprocessFlags::STDIN_PIPE
            | gio::SubprocessFlags::STDOUT_PIPE
            | gio::SubprocessFlags::STDERR_SILENCE;
        let Ok(child) = gio::Subprocess::newv(
            &[
                "/usr/bin/python3".as_ref(),
                "-I".as_ref(),
                "-B".as_ref(),
                "-c".as_ref(),
                include_str!("web_login.py").as_ref(),
            ],
            flags,
        ) else {
            self.warn(message("webkit"), false);
            return;
        };
        self.sources.cancel();
        let request = self.sources.request.get();
        self.sources.web.replace(Some(child.clone()));
        self.view.set_sensitive(false);
        self.warn(tr("请在独立窗口完成网页登录。"), false);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let result = child.communicate_utf8_future(Some(url.to_string())).await;
            if request != ui.sources.request.get() || ui.closed.get() {
                return;
            }
            ui.sources.web.take();
            ui.view.set_sensitive(true);
            ui.notice.set_revealed(false);
            let Ok((text, _)) = result else {
                ui.warn(message("webkit"), false);
                return;
            };
            if !child.is_successful() {
                ui.warn(message("webkit"), false);
                return;
            }
            let Some(text) = text.filter(|s| !s.is_empty()) else {
                return;
            };
            let Ok(mut data) = serde_json::from_str::<Value>(&text) else {
                ui.warn(message("login_failed"), false);
                return;
            };
            let current = data["url"].as_str().and_then(https);
            if !current.is_some_and(|current| current.origin() == url.origin()) {
                ui.warn(message("invalid_origin"), false);
                return;
            }
            data["op"] = json!("web");
            ui.change(source.scoped(data));
        });
    }
}

#[test]
fn only_credential_free_https_for_website_actions() {
    assert!(https("https://shelf.invalid/login").is_some());
    for bad in [
        "file:///etc/hosts",
        "http://shelf.invalid",
        "javascript:noop()",
        "https://shelf.invalid@other.invalid",
    ] {
        assert!(https(bad).is_none());
    }
}
