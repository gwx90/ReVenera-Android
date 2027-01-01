use super::*;
use crate::sources::{Listing, Preview};

impl Ui {
    pub(super) fn add_sources(self: &Rc<Self>, body: &gtk::Box, external: bool) {
        let builtins = group(body, "内置漫画源");
        builtins.add(&self.action(
            "xkcd",
            "公开漫画，无需登录",
            "image-x-generic-symbolic",
            |ui| {
                ui.prepare(json!({"op":"prepare","builtin":"xkcd"}));
            },
        ));
        builtins.add(&self.action(
            "Komga",
            "连接自己的 HTTPS 服务器",
            "network-server-symbolic",
            |ui| {
                ui.address("连接 Komga", "服务器地址", |ui, server| {
                    ui.prepare(json!({"op":"prepare","builtin":"komga","server":server}));
                });
            },
        ));
        if !external {
            builtins.set_description(Some("此版本仅提供内置漫画源。"));
            return;
        }
        let catalogs = group(body, "漫画源目录");
        for (title, owner, url) in [
            ("Venera 原版", "venera-app", "official"),
            ("社区增强", "Souitou-iop", "community"),
        ] {
            catalogs.add(&self.action(title, owner, "view-list-symbolic", move |ui| {
                ui.catalog(title, url)
            }));
        }
        catalogs.add(&self.action(
            "打开其他目录",
            "输入 HTTPS 目录地址",
            "network-workgroup-symbolic",
            |ui| {
                ui.address("打开其他目录", "目录地址", |ui, url| {
                    ui.catalog("其他目录", url)
                });
            },
        ));
        let import = group(body, "导入漫画源");
        import.add(&self.action(
            "从文件导入",
            "选择本地 JS 文件，最大 4 MiB",
            "document-open-symbolic",
            |ui| ui.source_file(None),
        ));
        import.add(&self.action(
            "从网址导入",
            "输入 HTTPS 脚本地址",
            "insert-link-symbolic",
            |ui| {
                ui.address("从网址导入", "脚本地址", |ui, url| {
                    ui.prepare(json!({"op":"prepare","url":url}))
                });
            },
        ));
    }

    fn address(
        self: &Rc<Self>,
        heading: &str,
        field: &str,
        done: impl FnOnce(&Rc<Self>, &str) + 'static,
    ) {
        self.source_form(
            heading,
            "请填写完整的 HTTPS 地址。",
            "继续",
            &[(field, false)],
            move |ui, values| {
                done(ui, values[0].trim());
            },
        );
    }

    fn catalog(self: &Rc<Self>, title: &'static str, url: &str) {
        self.source_call(
            json!({"op":"catalog","url":url}),
            move |ui, entries: Vec<Listing>| {
                ui.show_catalog(title, entries);
            },
        );
    }

    pub(super) fn check_updates(self: &Rc<Self>) {
        #[derive(serde::Deserialize)]
        struct Updates {
            items: Vec<Listing>,
            failed: Vec<String>,
        }
        self.source_call(json!({"op":"updates"}), |ui, result: Updates| {
            let failed = result.failed.len();
            if result.items.is_empty() {
                if failed == 0 {
                    ui.warn("没有可用的漫画源更新。", false);
                } else {
                    ui.warn(
                        &format!("没有发现更新，另有 {failed} 个漫画源检查失败。"),
                        false,
                    );
                }
                return;
            }
            let title = if failed == 0 {
                "可用更新".to_string()
            } else {
                format!("可用更新 · {failed} 个检查失败")
            };
            ui.show_catalog(&title, result.items);
        });
    }

    fn show_catalog(self: &Rc<Self>, title: &str, entries: Vec<Listing>) {
        let Some(state) = self.sources.state() else {
            return;
        };
        let dialog = adw::Dialog::builder()
            .title(title)
            .content_width(480)
            .content_height(600)
            .build();
        let toolbar = adw::ToolbarView::new();
        toolbar.add_top_bar(&adw::HeaderBar::new());
        let search = gtk::SearchEntry::builder()
            .placeholder_text("搜索名称或标识")
            .build();
        name(&search, "搜索名称或标识");
        let close = dialog.downgrade();
        search.connect_stop_search(move |search| {
            if search.text().is_empty() {
                if let Some(dialog) = close.upgrade() {
                    dialog.close();
                }
            } else {
                search.set_text("");
            }
        });
        pad(&search, 12);
        toolbar.add_top_bar(&search);
        let list = gtk::ListBox::builder()
            .selection_mode(gtk::SelectionMode::None)
            .css_classes(["boxed-list"])
            .build();
        pad(&list, 12);
        let placeholder = label("没有符合条件的漫画源", "dim-label");
        pad(&placeholder, 12);
        list.set_placeholder(Some(&placeholder));
        for entry in entries {
            let mut subtitle = format!("{} · {}", entry.key, entry.version);
            if let Some(s) = state.items.iter().find(|s| s.key == entry.key) {
                subtitle.push_str(&format!(" · 已安装 {}", s.version));
            }
            let weak = dialog.downgrade();
            let row = self.action(
                &entry.name,
                &subtitle,
                "network-server-symbolic",
                move |ui| {
                    if let Some(dialog) = weak.upgrade() {
                        dialog.close();
                        ui.prepare(json!({
                            "op":"prepare",
                            "key":entry.key,
                            "url":entry.url,
                            "minimum":entry.version,
                        }));
                    }
                },
            );
            list.append(&row);
        }
        let weak = list.downgrade();
        search.connect_search_changed(move |search| {
            let query = search.text().trim().to_lowercase();
            if let Some(list) = weak.upgrade() {
                list.set_filter_func(move |item| {
                    let row = item.downcast_ref::<adw::ActionRow>().unwrap();
                    row.title().to_lowercase().contains(&query)
                        || row
                            .subtitle()
                            .is_some_and(|s| s.to_lowercase().contains(&query))
                });
            }
        });
        toolbar.set_content(Some(
            &gtk::ScrolledWindow::builder()
                .child(&list)
                .hscrollbar_policy(gtk::PolicyType::Never)
                .build(),
        ));
        dialog.set_child(Some(&toolbar));
        dialog.set_focus(Some(&search));
        dialog.present(Some(&self.window));
    }

    pub(super) fn source_file(self: &Rc<Self>, expected: Option<String>) {
        let filter = gtk::FileFilter::new();
        filter.set_name(Some("漫画源脚本（JS）"));
        filter.add_suffix("js");
        let filters = gio::ListStore::new::<gtk::FileFilter>();
        filters.append(&filter);
        let dialog = gtk::FileDialog::builder()
            .modal(true)
            .title("导入漫画源")
            .filters(&filters)
            .default_filter(&filter)
            .accept_label("检查")
            .build();
        let ui = self.clone();
        let generation = self.generation.get();
        glib::spawn_future_local(async move {
            let file = dialog.open_future(Some(&ui.window)).await;
            if ui.closed.get() || generation != ui.generation.get() {
                return;
            }
            let path = match file {
                Ok(file) => file.path(),
                Err(e)
                    if e.matches(gtk::DialogError::Dismissed)
                        || e.matches(gtk::DialogError::Cancelled) =>
                {
                    return
                }
                _ => None,
            };
            let Some(path) = path else {
                ui.warn(message("file"), false);
                return;
            };
            ui.source_task(
                true,
                move |shelf| {
                    let script = model::read_script(&path)?;
                    perform(
                        &shelf,
                        json!({"op":"prepare","script":script,"key":expected.unwrap_or_default()}),
                    )
                },
                |ui, result| match result {
                    Ok(preview) => ui.trust(preview, true),
                    Err(code) => ui.warn(message(&code), false),
                },
            );
        });
    }

    pub(super) fn prepare(self: &Rc<Self>, request: Value) {
        let external = request.get("builtin").is_none();
        self.source_call(request, move |ui, preview| ui.trust(preview, external));
    }

    fn trust(self: &Rc<Self>, preview: Preview, external: bool) {
        let mut info = format!("{} · {}\n{}", preview.name, preview.version, preview.key);
        if external {
            info.push_str("\n\n脚本可读取你交给此源的登录信息，并访问下方网站。请仅安装可信脚本。可编辑允许的 HTTPS 站点，每行一项。");
        } else if !preview.origins.is_empty() {
            info.push_str(&format!("\n\n将连接 {}", preview.origins.join("、")));
        }
        if preview.update {
            info.push_str("\n\n更新后需要重新登录和授权。");
        }
        let dialog = adw::AlertDialog::builder()
            .heading(if preview.update {
                "更新漫画源？"
            } else {
                "安装漫画源？"
            })
            .body(info)
            .body_use_markup(false)
            .close_response("cancel")
            .default_response("cancel")
            .build();
        let origins = gtk::TextView::builder()
            .wrap_mode(gtk::WrapMode::Char)
            .accepts_tab(false)
            .top_margin(8)
            .bottom_margin(8)
            .left_margin(8)
            .right_margin(8)
            .build();
        if external {
            origins.buffer().set_text(&preview.origins.join("\n"));
            name(&origins, "允许的 HTTPS 站点，每行一项");
            let scroll = gtk::ScrolledWindow::builder()
                .child(&origins)
                .height_request(96)
                .hscrollbar_policy(gtk::PolicyType::Never)
                .has_frame(true)
                .build();
            dialog.set_extra_child(Some(&scroll));
        }
        dialog.add_response("cancel", "取消");
        dialog.add_response(
            "trust",
            if preview.update {
                "确认更新"
            } else {
                "确认安装"
            },
        );
        dialog.set_response_appearance("trust", adw::ResponseAppearance::Suggested);
        let ui = self.clone();
        let generation = self.generation.get();
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await != "trust"
                || ui.closed.get()
                || generation != ui.generation.get()
            {
                return;
            }
            let mut request = json!({"op":"commit","ticket":preview.ticket});
            if external {
                let buffer = origins.buffer();
                let (start, end) = buffer.bounds();
                let text = buffer.text(&start, &end, false);
                request["origins"] = json!(text
                    .lines()
                    .map(str::trim)
                    .filter(|line| !line.is_empty())
                    .collect::<Vec<_>>());
            }
            ui.source_call(request, move |ui, _: State| {
                ui.refresh();
                ui.toast(if preview.update {
                    "已更新漫画源"
                } else {
                    "已安装漫画源"
                });
            });
        });
    }
}
