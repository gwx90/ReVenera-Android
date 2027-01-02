//! The sidebar and Discover share the same shelf. Keep UI state on the GTK
//! thread, and run every operation except the in-memory snapshot off it.
mod account;
mod add;
mod collections;
mod detail;
mod discover;
mod feeds;
mod home;
mod search;
mod settings;

use super::*;
use crate::browse::{
    self, Book, Choice, Detail, Feed, Filter, Info, Kind, Reading, Scope, View, Work,
};
use crate::sources::{self as model, perform, Comic, Source, State};
use revenera_core::SourceShelf;
use serde::de::DeserializeOwned;
use serde_json::{json, Value};
use std::sync::Arc;

#[derive(Default)]
pub(super) struct Sources {
    collection: collections::Desk,
    shelf: RefCell<Option<Arc<SourceShelf>>>,
    opening: Cell<bool>,
    failed: Cell<bool>,
    request: Cell<u64>,
    active: Cell<bool>,
    web: RefCell<Option<gio::Subprocess>>,
    jobs: RefCell<std::collections::VecDeque<Box<dyn FnOnce()>>>,
    running: Cell<usize>,
    images: RefCell<std::collections::VecDeque<((String, String), gdk::MemoryTexture)>>,
    settings: RefCell<Option<Vec<settings::Setting>>>,
    // Reuse titles loaded while browsing without running a script when
    // rendering the home editor or module header.
    rank_labels: RefCell<HashMap<(String, String), Vec<Choice>>>,
}

impl Sources {
    pub(super) fn cancel(&self) {
        self.request.set(self.request.get().wrapping_add(1));
        self.jobs.borrow_mut().clear();
        if self.active.replace(false) || self.running.get() > 0 {
            if let Some(shelf) = self.shelf.borrow().as_ref() {
                shelf.cancel(String::new());
            }
        }
        if let Some(web) = self.web.take() {
            web.force_exit();
        }
    }

    pub(super) fn state(&self) -> Option<State> {
        let mut state: State =
            perform(self.shelf.borrow().as_deref()?, json!({"op":"state"})).ok()?;
        let labels = self.rank_labels.borrow();
        for source in &mut state.items {
            if let Some(choices) = labels.get(&(source.key.clone(), source.session_id.clone())) {
                source.rank_labels.clone_from(choices);
            }
        }
        Some(state)
    }
}

pub(super) fn message(code: &str) -> &'static str {
    match code {
        "no_source" => tr("还没有漫画源，请先添加。"),
        "disabled" => tr("漫画源已停用，请先启用。"),
        "denied" => tr("排行榜尚未获得此源的授权。"),
        "login_required" => tr("请登录此漫画源后继续。"),
        "login_expired" => tr("登录已过期，请重新登录。"),
        "login_failed" => tr("登录失败，请检查账号或凭据。"),
        "no_ranking" => tr("此漫画源未提供该榜单。"),
        "missing_channel" => tr("原栏目不可用，请重新选择。"),
        "image" => tr("无法读取图片，请重新加载。"),
        "missing_page" => tr("原阅读页已不存在，请重新选择章节。"),
        "unresolved_chapter" => {
            tr("无法确认上次阅读的章节。进度已保留，请从详情或下载中选择章节。")
        }
        "offline" => tr("无法连接漫画源，请检查网络后重试。"),
        "timeout" => tr("连接超时，请稍后重试。"),
        "busy" => tr("漫画源正忙，请稍后重试。"),
        "unsupported" => tr("此漫画源不支持该操作。"),
        "invalid_source" => tr("无法识别漫画源，请检查格式与版本。"),
        "invalid_origin" => tr("请检查 HTTPS 地址。"),
        "invalid_arguments" => tr("输入格式不正确，请检查后重试。"),
        "wrong_source" => tr("漫画源标识不一致，已取消更新。"),
        "older_version" => tr("此版本过旧，请选择更新版本。"),
        "stale" => tr("漫画源已改变，请重新确认。"),
        "limit" => tr("内容超出大小限制。"),
        "no_space" | "disk_full" => tr("磁盘空间不足。释放空间后可重试。"),
        "missing_download" | "incomplete" => tr("下载不完整，无法离线阅读。"),
        "conflict" => tr("收藏夹已经关联到其他来源，或是已有的本地收藏夹。请选择其他名称。"),
        "missing_folder" => tr("收藏夹不存在，请重新选择。"),
        "not_downloaded" => tr("本章未下载或文件已损坏，请检查下载队列。"),
        "duplicate" => tr("名称已存在。"),
        "storage" => tr("无法读写漫画源，请检查数据目录与系统密钥环。"),
        "file" => tr("无法读取文件，请选择 UTF-8 编码的 JS 文件。"),
        "webkit" => tr("未能打开网页登录。请安装 WebKitGTK 6 与 Python 绑定，或使用其他登录方式。"),
        "cancelled" => tr("操作已取消。"),
        _ => tr("漫画源请求失败，请稍后重试或检查更新。"),
    }
}

fn row(title: &str, subtitle: &str) -> adw::ActionRow {
    adw::ActionRow::builder()
        .use_markup(false)
        .title(title)
        .subtitle(subtitle)
        .title_lines(2)
        .subtitle_lines(3)
        .build()
}

fn group(body: &gtk::Box, title: &str) -> adw::PreferencesGroup {
    let group = adw::PreferencesGroup::builder().title(title).build();
    body.append(&group);
    group
}

impl Ui {
    pub(super) fn configure_network(&self) {
        if let Some(shelf) = self.sources.shelf.borrow().as_deref() {
            let library = self.library.borrow();
            let p = &library.state.profile;
            let timeout = if matches!(p.timeout, 5 | 10 | 20 | 30) {
                p.timeout
            } else {
                10
            };
            if perform::<Value>(
                shelf,
                json!({"op":"networkOptions","timeout":timeout,"offline":p.offline}),
            )
            .is_err()
            {
                self.toast(tr("未能应用网络偏好设置。"));
            }
        }
    }

    pub(super) fn action(
        self: &Rc<Self>,
        title: &str,
        subtitle: &str,
        icon: &str,
        callback: impl Fn(&Rc<Self>) + 'static,
    ) -> adw::ActionRow {
        let row = row(title, subtitle);
        row.set_activatable(true);
        row.add_prefix(&gtk::Image::from_icon_name(icon));
        row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
        let weak = Rc::downgrade(self);
        row.connect_activated(move |_| {
            if let Some(ui) = weak.upgrade() {
                callback(&ui);
            }
        });
        row
    }

    fn source_state(self: &Rc<Self>, body: &gtk::Box) -> Option<State> {
        if let Some(state) = self.sources.state() {
            return Some(state);
        }
        let group = group(body, tr("漫画源"));
        if self.sources.failed.get() || self.sources.shelf.borrow().is_some() {
            group.add(&self.action(
                tr("重新打开漫画源"),
                message("storage"),
                "view-refresh-symbolic",
                |ui| {
                    ui.sources.failed.set(false);
                    ui.sources.shelf.take();
                    ui.refresh();
                },
            ));
            return None;
        }
        group.add(&row(tr("正在打开漫画源…"), ""));
        self.open_shelf();
        None
    }

    fn open_shelf(self: &Rc<Self>) {
        if self.sources.shelf.borrow().is_some() || self.closed.get() {
            return;
        }
        if !self.sources.opening.replace(true) {
            let dir = glib::user_data_dir().join(crate::ID);
            let ui = self.clone();
            glib::spawn_future_local(async move {
                let result = gio::spawn_blocking(move || model::open(&dir))
                    .await
                    .ok()
                    .flatten();
                ui.sources.opening.set(false);
                ui.sources.failed.set(result.is_none());
                ui.sources.shelf.replace(result);
                if !ui.closed.get() && !ui.sources.failed.get() {
                    ui.configure_network();
                    ui.shelf_ready();
                }
                let visible = matches!(
                    ui.nav.borrow().page,
                    Page::List(
                        Section::Sources
                            | Section::Explore
                            | Section::Categories
                            | Section::Favorites
                            | Section::Pictures
                            | Section::Updates
                            | Section::Downloads
                    ) | Page::Online(_)
                        | Page::TagCategory { .. }
                        | Page::Search(_)
                        | Page::Source(_)
                        | Page::SourceSettings(_)
                );
                if !ui.closed.get() && visible {
                    ui.refresh();
                }
            });
        }
    }

    // Any navigation, including source/period changes, invalidates prior work.
    // A slow source cannot replace the next source's rows or login prompts.
    fn source_task<T: Send + 'static>(
        self: &Rc<Self>,
        blocking: bool,
        work: impl FnOnce(Arc<SourceShelf>) -> Result<T, String> + Send + 'static,
        done: impl FnOnce(&Rc<Self>, Result<T, String>) + 'static,
    ) {
        let Some(shelf) = self.sources.shelf.borrow().clone() else {
            return;
        };
        self.sources.cancel();
        let request = self.sources.request.get();
        self.sources.active.set(true);
        if blocking {
            self.view.set_sensitive(false);
            self.warn(tr("正在处理漫画源…"), false);
        }
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if request != ui.sources.request.get() || ui.closed.get() {
                return;
            }
            let result = gio::spawn_blocking(move || work(shelf))
                .await
                .unwrap_or_else(|_| Err("source_error".into()));
            if request != ui.sources.request.get() || ui.closed.get() {
                return;
            }
            ui.sources.active.set(false);
            if blocking {
                ui.view.set_sensitive(true);
                ui.notice.set_revealed(false);
            }
            done(&ui, result);
        });
    }

    fn source_call<T: DeserializeOwned + Send + 'static>(
        self: &Rc<Self>,
        request: Value,
        done: impl FnOnce(&Rc<Self>, T) + 'static,
    ) {
        let invalidate = matches!(
            request["op"].as_str(),
            Some(
                "login" | "web" | "cookies" | "logout" | "enable" | "remove" | "commit" | "setting"
            )
        );
        // Revocation invalidates issued media. Granting a ranking should
        // leave the current Discover list and its cursor in place.
        let invalidate = invalidate || (request["op"] == "grant" && request["value"] == false);
        let key = request["key"].as_str().unwrap_or_default().to_owned();
        self.source_task(
            true,
            move |shelf| perform(&shelf, request),
            move |ui, result| match result {
                Ok(data) => {
                    if invalidate {
                        ui.invalidate_source(&key);
                    }
                    done(ui, data);
                }
                Err(code) => {
                    if code == "login_expired" {
                        ui.invalidate_source(&key);
                    }
                    ui.refresh();
                    ui.warn(message(&code), false);
                }
            },
        );
    }

    fn change(self: &Rc<Self>, request: Value) {
        let removed = request["op"] == "remove";
        self.source_call(request, move |ui, _: State| {
            if removed {
                ui.back();
            } else {
                ui.refresh();
            }
        });
    }

    pub(super) fn source_page(self: &Rc<Self>, body: &gtk::Box, key: Option<&str>) {
        let Some(state) = self.source_state(body) else {
            return;
        };
        if let Some(key) = key {
            if let Some(source) = state.items.iter().find(|s| s.key == key) {
                self.source_details(body, &state, source);
            } else {
                self.empty(body, Section::Sources, tr("此漫画源已移除。"));
                self.link(body, Section::Sources);
            }
            return;
        }
        let installed = group(body, tr("已安装"));
        if state.external && state.items.iter().any(|s| s.builtin.is_empty()) {
            let update = gtk::Button::builder()
                .label(tr("检查更新"))
                .css_classes(["flat"])
                .build();
            let weak = Rc::downgrade(self);
            update.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.check_updates();
                }
            });
            installed.set_header_suffix(Some(&update));
        }
        if state.items.is_empty() {
            installed.add(&row(
                tr("还没有漫画源"),
                tr("从下方添加漫画源，浏览和搜索在线漫画。"),
            ));
        }
        for s in &state.items {
            let key = s.key.clone();
            let status = if !s.enabled {
                tr("已停用")
            } else if state.selected == key {
                tr("当前漫画源")
            } else {
                tr("已启用")
            };
            let login = if s.logged { tr(" · 已登录") } else { "" };
            installed.add(&self.action(
                &s.name,
                &format!("{status}{login} · {} · {}", s.key, s.version),
                if state.selected == key {
                    "object-select-symbolic"
                } else {
                    "network-server-symbolic"
                },
                move |ui| ui.navigate(Page::Source(key.clone()), None),
            ));
        }
        self.add_sources(body, state.external);
    }

    fn source_details(self: &Rc<Self>, body: &gtk::Box, state: &State, s: &Source) {
        let source = group(body, tr("漫画源"));
        let desc = if s.builtin.is_empty() {
            tr("脚本")
        } else {
            tr("内置")
        };
        source.add(&row(
            &s.name,
            &format!("{desc} · {} · {}", s.key, s.version),
        ));
        if !s.origins.is_empty() {
            let origins = row(tr("允许访问的网站"), &s.origins.join("\n"));
            origins.set_subtitle_lines(0);
            source.add(&origins);
        }
        source.add(&self.toggle(tr("启用漫画源"), "", "enable", s, s.enabled));
        if s.enabled {
            if state.selected == s.key {
                source.add(&self.action(
                    tr("前往发现"),
                    tr("正在使用此漫画源"),
                    "find-location-symbolic",
                    |ui| ui.select(Section::Explore),
                ));
            } else {
                let key = s.key.clone();
                source.add(&self.action(
                    tr("设为当前漫画源"),
                    tr("在“发现”中使用"),
                    "object-select-symbolic",
                    move |ui| ui.change(json!({"op":"select","key":key})),
                ));
            }
            if s.search || !s.ranking.is_empty() {
                let key = s.key.clone();
                source.add(&self.action(
                    tr("测试连接"),
                    tr("向此源请求一条公开书目或排行"),
                    "network-transmit-receive-symbolic",
                    move |ui| {
                        ui.source_call(json!({"op":"probe","key":key}), |ui, book: Comic| {
                            ui.warn(
                                &tr_format!(
                                    "连接成功 · {}",
                                    "連接成功 · {}",
                                    "Connected · {}",
                                    book.title
                                ),
                                false,
                            );
                        });
                    },
                ));
            }
            if !s.ranking.is_empty() {
                let permissions = group(body, tr("模块权限"));
                permissions.add(&self.toggle(
                    tr("允许读取排行榜"),
                    tr("仅限此漫画源，可随时撤销。"),
                    "grant",
                    s,
                    s.granted,
                ));
            }
        }
        if s.enabled || s.logged {
            self.account_group(body, s, state.persistent);
        }
        let manage = group(body, tr("管理"));
        if state.external && s.builtin.is_empty() {
            if s.enabled {
                let key = s.key.clone();
                manage.add(&self.action(
                    tr("源设置"),
                    tr("配置此脚本提供的选项"),
                    "preferences-system-symbolic",
                    move |ui| ui.navigate(Page::SourceSettings(key.clone()), None),
                ));
            }
            let key = s.key.clone();
            manage.add(&self.action(
                tr("编辑脚本"),
                tr("修改后需重新登录和授权"),
                "document-edit-symbolic",
                move |ui| ui.edit_script(key.clone()),
            ));
            if !s.url.is_empty() {
                let url = s.url.clone();
                let key = s.key.clone();
                manage.add(&self.action(
                    tr("检查更新"),
                    tr("下载后确认，再替换此源"),
                    "view-refresh-symbolic",
                    move |ui| ui.prepare(json!({"op":"prepare","url":url,"key":key})),
                ));
            } else {
                let key = s.key.clone();
                manage.add(&self.action(
                    tr("从文件更新"),
                    tr("选择相同标识的 JS 文件"),
                    "document-open-symbolic",
                    move |ui| ui.source_file(Some(key.clone())),
                ));
            }
        }
        let key = s.key.clone();
        let digest = s.script_digest.clone();
        let remove = self.action(
            tr("移除漫画源"),
            tr("同时清除此源的登录信息和授权"),
            "user-trash-symbolic",
            move |ui| {
                ui.confirm_source(
                    tr("移除漫画源？"),
                    tr("同时清除此源的登录信息和授权。本地漫画会保留。"),
                    tr("确认移除"),
                    json!({"op":"remove","key":key,"scriptDigest":digest}),
                );
            },
        );
        remove.add_css_class("error");
        manage.add(&remove);
    }

    fn toggle(
        self: &Rc<Self>,
        title: &str,
        subtitle: &str,
        op: &'static str,
        source: &Source,
        active: bool,
    ) -> adw::SwitchRow {
        let toggle = adw::SwitchRow::builder()
            .title(title)
            .subtitle(subtitle)
            .active(active)
            .build();
        let key = source.key.clone();
        let digest = source.script_digest.clone();
        let weak = Rc::downgrade(self);
        toggle.connect_active_notify(move |row| {
            if let Some(ui) = weak.upgrade() {
                ui.change(json!({"op":op,"key":key,"scriptDigest":digest,"value":row.is_active()}));
            }
        });
        toggle
    }

    fn confirm_source(self: &Rc<Self>, title: &str, body: &str, accept: &str, request: Value) {
        let dialog = adw::AlertDialog::builder()
            .heading(title)
            .body(body)
            .close_response("cancel")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("confirm", accept);
        dialog.set_response_appearance("confirm", adw::ResponseAppearance::Destructive);
        let ui = self.clone();
        let generation = self.generation.get();
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await == "confirm"
                && !ui.closed.get()
                && ui.generation.get() == generation
            {
                ui.change(request);
            }
        });
    }
}
