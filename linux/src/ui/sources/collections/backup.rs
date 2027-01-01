//! Local files and WebDAV use the same non-mutating preview. All credentials
//! are scoped to one request. Only the server revision remains in memory.
use super::*;
use crate::library::backup::{Inspection, Plan};
use serde::Deserialize;

fn parts() -> [(&'static str, &'static str); 5] {
    [
        ("history", tr("阅读历史与章节进度")),
        ("favorites", tr("本地收藏与文件夹")),
        ("pictures", tr("图片收藏")),
        ("downloads", tr("下载计划")),
        ("preferences", tr("可同步偏好设置")),
    ]
}
#[derive(Clone, Copy, PartialEq)]
enum Operation {
    Export,
    Import,
    Push,
    Pull,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct Reply {
    content: String,
    etag: String,
}

fn valid_address(address: &str) -> bool {
    !address.contains(['\\', '\n', '\r', '\t'])
        && url::Url::parse(address).is_ok_and(|u| {
            u.scheme() == "https"
                && u.host().is_some()
                && u.username().is_empty()
                && u.password().is_none()
                && u.query().is_none()
                && u.fragment().is_none()
                && !u.path().ends_with('/')
        })
}

fn problem(code: &str) -> &'static str {
    match code {
        "invalid_arguments" | "unsupported" | "source_error" => {
            tr("无法识别书库备份，请检查格式和版本。")
        }
        "limit" => tr("备份过大。文件上限 16 MiB，导出时可取消图片收藏。"),
        "conflict" => tr("书库或服务器文件已变化，请重新读取并确认。"),
        "different_file" => tr("本机有同名但内容不同的漫画。请先核对副本，再恢复。"),
        "rollback" => tr("无法恢复旧的书库记录，已保留副本并停止写入。"),
        "storage" => tr("读写书库失败，请检查文件权限和可用空间。"),
        "network" | "offline" | "denied" | "login_failed" => {
            tr("同步失败，请检查网络、HTTPS 文件地址和账号权限。")
        }
        _ => message(code),
    }
}

impl Ui {
    pub(in crate::ui) fn backup(self: &Rc<Self>) {
        if self.library.borrow().read_only {
            self.toast(problem("storage"));
            return;
        }
        self.change_library(Value::Null, |ui, _| {
            if !ui.privacy.hidden() {
                ui.backup_dialog();
            }
        });
    }
    fn backup_dialog(self: &Rc<Self>) {
        let d = adw::PreferencesDialog::builder()
            .title(tr("备份与同步"))
            .content_width(540)
            .content_height(690)
            .search_enabled(false)
            .build();
        let page = adw::PreferencesPage::new();
        d.add(&page);
        let local=adw::PreferencesGroup::builder().title(tr("书库备份"))
        .description(tr("只迁移所选数据。不会备份账号、密码、文件授权、漫画源或漫画原件。备份文件未加密，请妥善保管。")).build();
        let scope = adw::PreferencesGroup::builder()
            .title(tr("传输内容"))
            .description(tr("文件上限 16 MiB。下载只恢复为暂停任务。"))
            .build();
        let selection = Rc::new(parts().map(|(key, title)| {
            let active = !self
                .library
                .borrow()
                .state
                .profile
                .exclusions
                .iter()
                .any(|x| x == key);
            let row = adw::SwitchRow::builder()
                .title(title)
                .active(active)
                .build();
            scope.add(&row);
            (key, row)
        }));
        let remote = adw::PreferencesGroup::builder()
            .title("WebDAV")
            .description(tr("填写完整的 HTTPS 文件地址。账号和密码只用于本次操作。要覆盖已有备份，请先读取服务器版本。")).build();
        let url = adw::EntryRow::builder()
            .title(tr("HTTPS 文件地址"))
            .input_purpose(gtk::InputPurpose::Url)
            .build();
        let username = adw::EntryRow::builder().title(tr("WebDAV 账号")).build();
        let password = adw::PasswordEntryRow::builder()
            .title(tr("WebDAV 密码"))
            .build();
        remote.add(&url);
        remote.add(&username);
        remote.add(&password);
        remote.set_sensitive(!self.library.borrow().state.profile.offline);
        for (group, title, subtitle, icon, operation) in [
            (
                &local,
                tr("导出书库备份"),
                tr("将所选数据写入 JSON 文件。"),
                "document-save-symbolic",
                Operation::Export,
            ),
            (
                &local,
                tr("导入书库备份"),
                tr("核对书目和进度后再合并。"),
                "document-open-symbolic",
                Operation::Import,
            ),
            (
                &remote,
                tr("从 WebDAV 读取"),
                tr("只预览，确认后合并。"),
                "folder-download-symbolic",
                Operation::Pull,
            ),
            (
                &remote,
                tr("上传到 WebDAV"),
                tr("新建或更新已读取的版本。"),
                "go-up-symbolic",
                Operation::Push,
            ),
        ] {
            group.add(&self.action(
                title,
                subtitle,
                icon,
                glib::clone!(
                    #[weak]
                    d,
                    #[strong]
                    selection,
                    #[weak]
                    url,
                    #[weak]
                    username,
                    #[weak]
                    password,
                    move |ui| {
                        let excluded: Vec<String> = selection
                            .iter()
                            .filter(|(_, row)| !row.is_active())
                            .map(|(key, _)| key.to_string())
                            .collect();
                        let mut request = json!({});
                        if matches!(operation, Operation::Push | Operation::Pull) {
                            let address = url.text().trim().to_string();
                            if !valid_address(&address) {
                                url.add_css_class("error");
                                url.set_title(tr("请输入无密码的 HTTPS 文件地址"));
                                url.grab_focus();
                                return;
                            }
                            request = json!({
                                "url": address,
                                "username": username.text().as_str(),
                                "password": password.text().as_str()
                            });
                        }
                        password.set_text("");
                        d.close();
                        if excluded.len() == parts().len() {
                            ui.toast(tr("请至少选择一种传输内容。"));
                            return;
                        }
                        let saved = ui
                            .library
                            .borrow_mut()
                            .save(|s| s.profile.exclusions = excluded.clone());
                        if saved.is_err() {
                            ui.toast(problem("storage"));
                            return;
                        }
                        let ui = ui.clone();
                        glib::spawn_future_local(async move {
                            if let Err(code) =
                                ui.transfer_backup(operation, excluded, request).await
                            {
                                if !ui.closed.get() {
                                    ui.toast(problem(&code));
                                }
                            }
                        });
                    }
                ),
            ));
        }
        page.add(&local);
        page.add(&scope);
        page.add(&remote);
        d.present(Some(&self.window));
    }

    async fn transfer_backup(
        self: &Rc<Self>,
        op: Operation,
        exclude: Vec<String>,
        mut request: Value,
    ) -> Result<(), String> {
        let shelf = self.sources.shelf.borrow().clone().ok_or("storage")?;
        let current = || !self.closed.get() && !self.privacy.hidden();
        let target = serde_json::to_vec(&(&request["url"], &request["username"]))
            .map_err(|_| "invalid_arguments")?;
        let target = glib::compute_checksum_for_data(glib::ChecksumType::Sha256, &target)
            .ok_or("invalid_arguments")?
            .to_string();
        if matches!(op, Operation::Export | Operation::Push) {
            let lib = self.library.borrow().clone();
            let export = shelf.clone();
            self.toast(tr("正在准备备份…"));
            let result = gio::spawn_blocking(move || {
                let host = lib.backup_host(&exclude)?;
                perform::<Reply>(
                    &export,
                    json!({"op":"backupExport","host":host,"exclude":exclude}),
                )
            })
            .await
            .map_err(|_| "storage")??;
            if !current() {
                return Ok(());
            }
            if op == Operation::Export {
                self.save_as(
                    tr("导出书库备份"),
                    "ReVenera.json",
                    result.content.into_bytes(),
                );
                return Ok(());
            }
            let etag = self
                .desk()
                .server_revision
                .borrow()
                .as_ref()
                .filter(|(key, _)| *key == target)
                .map(|(_, value)| value.clone())
                .unwrap_or_default();
            let confirm = adw::AlertDialog::builder()
                .heading(if etag.is_empty() {
                    tr("新建服务器备份？")
                } else {
                    tr("更新服务器备份？")
                })
                .body(if etag.is_empty() {
                    tr("如果服务器已有同名文件，上传将取消。")
                } else {
                    tr("仅当服务器文件与上次读取的版本一致时，才用本次选择的内容替换整个文件。")
                })
                .close_response("cancel")
                .build();
            confirm.add_response("cancel", tr("取消"));
            confirm.add_response("apply", tr("上传"));
            confirm.set_response_appearance("apply", adw::ResponseAppearance::Suggested);
            if confirm.choose_future(Some(&self.window)).await != "apply" || !current() {
                return Ok(());
            }
            request["op"] = json!("syncPush");
            request["content"] = Value::String(result.content);
            request["etag"] = Value::String(etag);
            let result = gio::spawn_blocking(move || perform::<Reply>(&shelf, request))
                .await
                .map_err(|_| "storage")??;
            self.desk()
                .server_revision
                .replace(Some((target, result.etag)));
            self.toast(tr("书库备份已上传"));
            return Ok(());
        }
        let content = if op == Operation::Import {
            let picker = gtk::FileDialog::builder()
                .title(tr("导入书库备份"))
                .accept_label(tr("预览"))
                .modal(true)
                .build();
            let Ok(file) = picker.open_future(Some(&self.window)).await else {
                return Ok(());
            };
            let path = file.path().ok_or("invalid_arguments")?;
            gio::spawn_blocking(move || exchange::read_folder(&path))
                .await
                .map_err(|_| "storage")??
        } else {
            request["op"] = json!("syncPull");
            let reader = shelf.clone();
            self.toast(tr("正在读取服务器备份…"));
            let result = gio::spawn_blocking(move || perform::<Reply>(&reader, request))
                .await
                .map_err(|_| "storage")??;
            self.desk()
                .server_revision
                .replace(Some((target, result.etag)));
            result.content
        };
        if self.closed.get() {
            return Ok(());
        }
        // A native chooser can take keyboard focus and activate the lock.
        // Keep the selected file in memory until the user unlocks the app.
        if self.privacy.hidden() {
            self.desk().pending_backup.replace(Some((content, exclude)));
            return Ok(());
        }
        self.inspect_backup(content, exclude).await
    }
    pub(in crate::ui) fn pending_backup(self: &Rc<Self>) {
        if let Some((content, exclude)) = self.desk().pending_backup.take() {
            let ui = self.clone();
            glib::spawn_future_local(async move {
                if let Err(code) = ui.inspect_backup(content, exclude).await {
                    ui.toast(problem(&code));
                }
            });
        }
    }
    async fn inspect_backup(
        self: &Rc<Self>,
        content: String,
        exclude: Vec<String>,
    ) -> Result<(), String> {
        let current = || !self.closed.get() && !self.privacy.hidden();
        if !current() {
            return Ok(());
        }
        let shelf = self.sources.shelf.borrow().clone().ok_or("storage")?;
        self.toast(tr("正在核对书目与进度…"));
        let lib = self.library.borrow().clone();
        let inspect = shelf.clone();
        let (plan, request) = gio::spawn_blocking(move || {
            let mut req = json!({"op":"backupInspect","exclude":exclude});
            req["content"] = Value::String(content);
            let inspection = perform::<Inspection>(&inspect, req.clone())?;
            let plan = lib.plan(inspection)?;
            req["op"] = json!("backupApply");
            req["revision"] = json!(plan.revision);
            req["localMap"] = json!(plan.map);
            Ok::<_, String>((plan, req))
        })
        .await
        .map_err(|_| "storage")??;
        if !current() || !self.confirm_backup(&plan).await || !current() {
            return Ok(());
        }
        if self.importing.get() || self.desk().saving.get() || self.committing.replace(true) {
            return Err("busy".into());
        }
        self.overlay.set_sensitive(false);
        let mut lib = self.library.borrow().clone();
        let result = gio::spawn_blocking(move || {
            let outcome = lib.commit_backup(plan, || perform::<Collection>(&shelf, request));
            (lib, outcome)
        })
        .await;
        self.committing.set(false);
        self.overlay.set_sensitive(true);
        let (lib, outcome) = result.map_err(|_| "storage")?;
        self.library.replace(lib);
        let data = outcome?;
        self.publish(Rc::new(data));
        self.apply_appearance();
        self.refresh();
        self.toast(tr("已合并书库备份。下载任务需手动继续。"));
        Ok(())
    }

    async fn confirm_backup(&self, plan: &Plan) -> bool {
        let s = &plan.summary;
        let mut text = tr_format!(
            "本地进度 {} 条，在线进度 {} 条\n收藏夹 {} 个，收藏 {} 部\n图片收藏 {} 张，下载计划 {} 项\n\n同一作品的进度和所选偏好将以备份为准。保留其他书目、现有文件和设备权限。",
            "本機進度 {} 條，在線進度 {} 條\n收藏夾 {} 個，收藏 {} 部\n圖片收藏 {} 張，下載計劃 {} 項\n\n同一作品的進度和所選偏好將以備份為準。保留其他書目、現有檔案和設備權限。",
            "Local positions {} · Online positions {}\nFolders {} · Favorites {}\nBookmarks {} · Downloads {}\n\nBackup positions and selected preferences replace their local equivalents. Other books, files and device permissions are preserved.",
            s.local, s.online, s.folders, s.favorites, s.pictures, s.downloads
        );
        if plan.missing > 0 {
            text.push_str(&tr_format!("\n\n未找到 {} 部本地漫画，相关进度和图片书签将跳过。请先导入原件再恢复。","\n\n未找到 {} 部本機漫畫，相關進度和圖片書簽將跳過。請先匯入原件再恢復。","\n\nMissing local comics {}. Their positions and bookmarks will be skipped. Import the originals before restoring.",
                plan.missing
            ));
        }
        let dialog = adw::AlertDialog::builder()
            .heading(tr("确认恢复书库？"))
            .body(text)
            .close_response("cancel")
            .default_response("cancel")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("apply", tr("合并备份"));
        dialog.set_response_appearance("apply", adw::ResponseAppearance::Suggested);
        dialog.choose_future(Some(&self.window)).await == "apply"
    }
}

#[test]
fn only_explicit_https_files_can_be_sync_targets() {
    assert!(valid_address("https://example.org/files/ReVenera.json"));
    for bad in [
        "http://example.org/files/a.json",
        "https://example.org/files/",
        "https://name:password@example.org/files/a.json",
        "https://example.org/a?token=test",
        "https://example.org/a#part",
    ] {
        assert!(!valid_address(bad));
    }
}
