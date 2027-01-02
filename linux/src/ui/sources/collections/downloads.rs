use super::*;
use serde::Deserialize;

#[derive(Deserialize)]
struct Archive {
    id: String,
    title: String,
    description: String,
}

#[derive(Deserialize)]
struct Archives {
    items: Vec<Archive>,
    #[serde(rename = "scriptDigest")]
    script_digest: String,
}

impl Archives {
    // Row zero always keeps the existing chapter picker.
    fn selected(&self, row: u32) -> Option<&Archive> {
        self.items.get(row.checked_sub(1)? as usize)
    }

    fn enqueue(&self, book: &Book, row: u32) -> Option<Value> {
        let archive = self.selected(row)?;
        Some(
            json!({"op":"enqueue","book":book,"archive":archive.id,"scriptDigest":self.script_digest}),
        )
    }
}

fn size(bytes: u64) -> String {
    glib::format_size(bytes).to_string()
}

fn progress(job: &Job) -> String {
    let status = match job.status {
        Status::Queued if job.done == 0 && job.bytes == 0 => tr("等待下载"),
        Status::Queued => tr("正在下载"),
        Status::Complete => tr("下载完成"),
        Status::Paused => tr("已暂停"),
        Status::Failed if job.error == "storage" => tr("保存失败，请检查磁盘空间和目录权限后重试"),
        Status::Failed => message(&job.error),
    };
    if job.archive {
        return if job.total_bytes == 0 {
            format!("{status} · {}", size(job.bytes))
        } else {
            format!("{status} · {} / {}", size(job.bytes), size(job.total_bytes))
        };
    }
    if job.total == 0 {
        return status.to_owned();
    }
    tr_format!(
        "{} · {} / {} 页 · {}",
        "{} · {} / {} 頁 · {}",
        "{} · {} / {} pages · {}",
        status,
        job.done,
        job.total,
        size(job.bytes)
    )
}

impl Ui {
    // A slow, unavailable or empty archive list must not block chapter selection.
    fn archive_picker(
        self: &Rc<Self>,
        book: &Book,
        chapters: &gtk::Box,
        selected: Rc<RefCell<Option<Value>>>,
        dialog: &adw::AlertDialog,
        checked: Rc<RefCell<Vec<bool>>>,
    ) -> gtk::ListBox {
        let rows = list();
        let has_chapters = !checked.borrow().is_empty();
        let picker = adw::ComboRow::builder()
            .title(tr("下载方式"))
            .subtitle(tr("正在读取整包选项…"))
            .subtitle_lines(3)
            .use_markup(false)
            .sensitive(false)
            .build();
        rows.append(&picker);
        let request = json!({"op":"archives","key":book.key,"id":book.id});
        let book = book.clone();
        self.request(
            request,
            glib::clone!(
                #[weak]
                picker,
                #[weak]
                rows,
                #[weak]
                chapters,
                #[weak]
                dialog,
                move |_, result: Result<Archives, String>| {
                    let options = match result {
                        Ok(options) if !options.items.is_empty() => options,
                        Ok(_) if has_chapters => return rows.set_visible(false),
                        _ => {
                            rows.remove(&picker);
                            let explanation = if has_chapters {
                                tr("整包暂时不可用，可按章节下载。")
                            } else {
                                tr("暂无可用的整包。")
                            };
                            return rows.append(&row(explanation, ""));
                        }
                    };
                    let initial = if has_chapters {
                        tr("按章节下载")
                    } else {
                        tr("选择整包")
                    };
                    let names = gtk::StringList::new(&[initial]);
                    for choice in &options.items {
                        names.append(&format!("{} · {}", tr("整包下载"), choice.title));
                    }
                    picker.set_model(Some(&names));
                    picker.set_selected(0);
                    picker.set_subtitle("");
                    picker.set_sensitive(true);
                    picker.connect_selected_notify(glib::clone!(
                        #[weak]
                        dialog,
                        move |row| {
                            let index = row.selected();
                            let option = options.selected(index);
                            dialog.set_heading(Some(if has_chapters && option.is_none() {
                                tr("下载章节")
                            } else {
                                tr("整包下载")
                            }));
                            dialog.set_response_enabled(
                                "apply",
                                option.is_some() || checked.borrow().contains(&true),
                            );
                            chapters.set_visible(has_chapters && option.is_none());
                            row.set_subtitle(option.map_or("", |item| item.description.as_str()));
                            selected.replace(options.enqueue(&book, index));
                        }
                    ));
                }
            ),
        );
        rows
    }

    pub(super) fn choose_download(
        self: &Rc<Self>,
        book: &Book,
        chapters: &[Chapter],
        archives: bool,
        title: &str,
    ) {
        let mut offer_archives = archives;
        if let Some(state) = self.snapshot() {
            for job in &state.downloads {
                if job.book.key == book.key && job.book.id == book.id {
                    if job.archive || chapters.is_empty() {
                        self.select(Section::Downloads);
                        return;
                    }
                    offer_archives = false;
                }
            }
        }
        let labels = chapters.iter().map(Chapter::label).collect::<Vec<_>>();
        let contents = gtk::Box::new(Vertical, 12);
        let archive = Rc::new(RefCell::new(None));
        let d = dialog(title, &contents, tr("加入队列"));
        d.set_response_enabled("apply", false);
        let (checks, selected) = checklist(
            &labels,
            tr("选择全部章节"),
            glib::clone!(
                #[weak]
                d,
                #[strong]
                archive,
                move |active| d.set_response_enabled("apply", active || archive.borrow().is_some())
            ),
        );
        checks.set_visible(!chapters.is_empty());
        if offer_archives {
            contents.append(&self.archive_picker(
                book,
                &checks,
                archive.clone(),
                &d,
                selected.clone(),
            ));
        }
        contents.append(&checks);
        d.set_body(&book.title);
        let chapters = chapters.to_vec();
        let book = book.clone();
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await != "apply" || ui.closed.get() {
                return;
            }
            if let Some(request) = archive.take() {
                ui.enqueue(request);
                return;
            }
            // Offline reading follows source order, regardless of which
            // subset was selected or which transfer was prioritized.
            let (positions, subset): (Vec<_>, Vec<_>) = chapters
                .into_iter()
                .enumerate()
                .zip(selected.borrow().iter())
                .filter_map(|(pair, active)| active.then_some(pair))
                .unzip();
            if subset.is_empty() {
                ui.toast(tr("请至少选择一个章节。"));
                return;
            }
            ui.enqueue(json!({"op":"enqueue","book":book,"chapters":subset,"positions":positions}));
        });
    }

    fn enqueue(self: &Rc<Self>, request: Value) {
        self.change_library(request, |ui, _| {
            let toast = adw::Toast::builder()
                .title(tr("已加入下载队列"))
                .button_label(tr("查看下载"))
                .action_name("win.downloads")
                .build();
            ui.overlay.add_toast(toast);
        });
    }

    // A completed title remains reachable from Local Comics even when its
    // source has been removed and the app starts without a network interface.
    pub(in crate::ui) fn downloaded_books(self: &Rc<Self>, body: &gtk::Box) -> bool {
        let Some(snapshot) = self.snapshot() else {
            return false;
        };
        if !snapshot.downloads.iter().any(Job::readable) {
            return false;
        }
        let group = group(body, tr("离线阅读"));
        let mut seen = std::collections::HashSet::new();
        for job in snapshot.downloads.iter().filter(|j| j.readable()) {
            let work = job.book.work();
            if !seen.insert(work.clone()) {
                continue;
            }
            let book = job.book.clone();
            let line = row(&book.title, &book.subtitle);
            let caption = tr_format!("离线阅读 {}", "離線閱讀 {}", "Read Offline {}", book.title);
            let play = self.tool("media-playback-start-symbolic", &caption, move |ui| {
                ui.open_saved(&book, None, None, true)
            });
            line.add_prefix(&play);
            line.set_activatable(true);
            line.connect_activated(move |_| play.emit_clicked());
            group.add(&line);
        }
        true
    }
    pub(super) fn downloads(self: &Rc<Self>, body: &gtk::Box, state: &Collection) {
        if !self.view_state().borrow().collection.checked_storage {
            self.view_state().borrow_mut().collection.checked_storage = true;
            self.edit(json!({"op":"library"}));
        }
        self.desk().progress.borrow_mut().clear();
        let storage = group(body, tr("存储空间"));
        let total = state.downloads.iter().map(|job| job.bytes).sum();
        let cache = row(
            &tr_format!(
                "下载文件 · {}",
                "下載檔案 · {}",
                "Downloads · {}",
                size(total)
            ),
            &tr_format!(
                "临时缓存 · {}",
                "臨時快取 · {}",
                "Temporary Cache · {}",
                size(state.cache_bytes)
            ),
        );
        let clear = gtk::Button::builder()
            .label(tr("清理缓存"))
            .valign(gtk::Align::Center)
            .build();
        let weak = Rc::downgrade(self);
        clear.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.change_library(json!({"op":"clearCache"}), |ui, _| {
                    ui.sources.images.borrow_mut().clear();
                    ui.toast(tr("已清理缓存，书库和下载文件已保留。"));
                });
            }
        });
        cache.add_suffix(&clear);
        storage.add(&cache);
        if self.desk().halted.get() {
            storage.add(&self.action(
                tr("重试下载队列"),
                tr("检查磁盘空间和目录权限后继续。"),
                "view-refresh-symbolic",
                |ui| {
                    ui.desk().halted.set(false);
                    ui.edit(json!({"op":"library"}));
                },
            ));
        }
        if state.downloads.is_empty() {
            self.empty(
                body,
                Section::Downloads,
                tr("还没有下载。打开漫画详情，选择要离线阅读的章节。"),
            );
            return;
        }
        let queue = group(body, tr("下载队列"));
        let done = group(body, tr("离线阅读"));
        queue.set_visible(state.downloads.iter().any(|j| !j.readable()));
        done.set_visible(state.downloads.iter().any(Job::readable));
        for job in &state.downloads {
            let label = if job.archive {
                tr("整包下载").into()
            } else {
                job.chapter.label()
            };
            let title = format!("{} · {}", job.book.title, label);
            let line = row(&title, &progress(job));
            name(&line, &title);
            if job.readable() {
                let book = job.book.clone();
                let ch = job.chapter.clone();
                let play = self.tool(
                    "media-playback-start-symbolic",
                    &tr_format!(
                        "离线阅读 {title}",
                        "離線閱讀 {title}",
                        "Read Offline {title}"
                    ),
                    move |ui| ui.open_saved(&book, Some(&ch), None, true),
                );
                line.add_prefix(&play);
                line.set_activatable(true);
                line.connect_activated(move |_| play.emit_clicked());
            } else {
                self.desk()
                    .progress
                    .borrow_mut()
                    .insert(job.job.clone(), line.downgrade());
                let (command, icon, label) = match job.status {
                    Status::Queued => ("pause", "media-playback-pause-symbolic", tr("暂停下载")),
                    Status::Paused => ("resume", "media-playback-start-symbolic", tr("继续下载")),
                    _ => ("resume", "view-refresh-symbolic", tr("重试下载")),
                };
                let id = job.job.clone();
                line.add_prefix(&self.tool(icon, &format!("{label} {title}"), move |ui| {
                    ui.desk().halted.set(false);
                    ui.edit(json!({"op":command,"job":id}));
                }));
                if job.status == Status::Queued {
                    let id = job.job.clone();
                    line.add_suffix(&self.tool(
                        "go-top-symbolic",
                        &tr_format!(
                            "优先下载 {title}",
                            "優先下載 {title}",
                            "Download First {title}"
                        ),
                        move |ui| ui.edit(json!({"op":"prioritize","job":id})),
                    ));
                }
            }
            let remove = if job.readable() {
                tr("删除下载")
            } else {
                tr("取消下载")
            };
            let id = job.job.clone();
            line.add_suffix(&self.tool(
                "user-trash-symbolic",
                &format!("{remove} {title}"),
                move |ui| {
                    let req = json!({"op":"cancelDownload","job":id});
                    ui.confirm(
                        &format!("{remove}？"),
                        &tr_format!("将移除「{title}」的下载文件，保留收藏和阅读进度。","將移除「{title}」的下載檔案，保留收藏和閱讀進度。","Remove downloaded files for “{title}”. Favorites and reading progress will be kept."),
                        remove,
                        move |ui| {
                            ui.change_library(req, |ui, _| ui.sources.images.borrow_mut().clear());
                        },
                    );
                },
            ));
            if job.readable() {
                done.add(&line);
            } else {
                queue.add(&line);
            }
        }
    }

    fn update_transfer(&self, job: &Job) {
        if let Some(row) = self
            .desk()
            .progress
            .borrow()
            .get(&job.job)
            .and_then(|r| r.upgrade())
        {
            row.set_subtitle(&progress(job));
        }
    }

    // A single archive step spans all its checkpoints. Poll the shared shelf
    // only while the queue is visible. Stop with the step or the window.
    fn watch_archive(self: &Rc<Self>, shelf: Arc<SourceShelf>, id: String) -> glib::JoinHandle<()> {
        let weak = Rc::downgrade(self);
        glib::spawn_future_local(async move {
            loop {
                glib::timeout_future_seconds(1).await;
                let Some(ui) = weak.upgrade().filter(|ui| !ui.closed.get()) else {
                    return;
                };
                if ui.nav.borrow().page != Page::List(Section::Downloads) {
                    continue;
                }
                let source = shelf.clone();
                let Ok(Ok(state)) = gio::spawn_blocking(move || {
                    perform::<Collection>(&source, json!({"op":"library"}))
                })
                .await
                else {
                    continue;
                };
                ui.publish(Rc::new(state));
                let Some(snapshot) = ui.snapshot() else {
                    return;
                };
                let Some(job) = snapshot
                    .downloads
                    .iter()
                    .find(|j| j.job == id && j.status == Status::Queued)
                else {
                    return;
                };
                ui.update_transfer(job);
            }
        })
    }

    // Commit each page before requesting the next. A terminal storage error
    // stops scheduling until the user retries. Cancellations can race a step.
    pub(super) fn run_download(self: &Rc<Self>) {
        if self.closed.get()
            || self.library.borrow().state.profile.offline
            || self.desk().downloading.get()
            || self.desk().halted.get()
        {
            return;
        }
        let Some(snapshot) = self.snapshot() else {
            return;
        };
        let Some(id) = snapshot.pending() else { return };
        let archive = snapshot.downloads.iter().any(|j| j.archive && j.job == id);
        let Some(shelf) = self.sources.shelf.borrow().clone() else {
            return;
        };
        self.desk().downloading.set(true);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let watcher = archive.then(|| ui.watch_archive(shelf.clone(), id.clone()));
            let req = json!({"op":"step","job":id});
            let result = gio::spawn_blocking(move || perform::<Collection>(&shelf, req))
                .await
                .unwrap_or_else(|_| Err("storage".into()));
            if let Some(watcher) = watcher {
                watcher.abort();
            }
            ui.desk().downloading.set(false);
            if ui.closed.get() {
                return;
            }
            match result {
                Ok(state) => {
                    ui.publish(Rc::new(state));
                    if let Some(state) = ui.snapshot() {
                        if let Some(job) = state
                            .downloads
                            .iter()
                            .find(|j| j.job == id && j.status == Status::Queued)
                        {
                            ui.update_transfer(job);
                        } else if matches!(
                            ui.nav.borrow().page,
                            Page::List(Section::Downloads | Section::Local)
                        ) {
                            // Publication replaces one archive job with individual chapters.
                            ui.refresh_collection();
                        }
                    }
                }
                Err(code) => {
                    if ui.snapshot().is_some_and(|s| {
                        s.downloads
                            .iter()
                            .any(|j| j.job == id && j.status == Status::Queued)
                    }) {
                        ui.desk().halted.set(true);
                        ui.toast(message(&code));
                        if matches!(
                            ui.nav.borrow().page,
                            Page::List(Section::Downloads | Section::Local)
                        ) {
                            ui.refresh_collection();
                        }
                    }
                }
            }
            ui.run_download();
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sources::Preview;

    #[test]
    fn archive_choice_queues_only_a_bound_id_and_can_be_paused_then_removed() {
        let root = tempfile::tempdir().unwrap();
        let shelf = SourceShelf::new(root.path().display().to_string(), true, vec![]).unwrap();
        let script = include_str!("../../../../../protocol/source/v1/browse.js");
        let source: Preview = perform(&shelf, json!({"op":"prepare","script":script})).unwrap();
        perform::<Value>(&shelf, json!({"op":"commit","ticket":source.ticket})).unwrap();
        let detail: Detail =
            perform(&shelf, json!({"op":"detail","key":source.key,"id":"007"})).unwrap();
        assert!(detail.archives);
        let choices: Archives =
            perform(&shelf, json!({"op":"archives","key":source.key,"id":"007"})).unwrap();
        assert_eq!(choices.items[0].title, "Original");
        assert_eq!(choices.items[0].description, "Four pages");
        assert!(choices.selected(0).is_none());
        let request = choices.enqueue(&detail.book, 1).unwrap();
        assert_eq!(request["archive"], "007");
        assert_eq!(request["scriptDigest"], choices.script_digest);
        assert!(
            request.get("chapters").is_none() && !request.to_string().contains("books.invalid")
        );
        let mut state: Collection = perform(&shelf, request).unwrap();
        let id = state.pending().unwrap();
        let job = &mut state.downloads[0];
        assert!(job.archive && !job.readable());
        job.bytes = 12345;
        assert!(progress(job).contains(&size(job.bytes)));
        job.total_bytes = 98765;
        assert!(progress(job).contains(&size(job.total_bytes)));
        let paused: Collection = perform(&shelf, json!({"op":"pause","job":id})).unwrap();
        assert!(paused.pending().is_none() && paused.downloads[0].status == Status::Paused);
        let removed: Collection = perform(&shelf, json!({"op":"cancelDownload","job":id})).unwrap();
        assert!(removed.downloads.is_empty() && removed.pending().is_none());
    }
}
