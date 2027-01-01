use super::*;

fn size(bytes: u64) -> String {
    glib::format_size(bytes).to_string()
}

fn progress(job: &Job) -> String {
    let status = match job.status {
        Status::Queued if job.done == 0 => "等待下载",
        Status::Queued => "正在下载",
        Status::Complete => "下载完成",
        Status::Paused => "已暂停",
        Status::Failed => message(&job.error),
    };
    if job.total == 0 {
        return status.to_owned();
    }
    format!(
        "{} · {} / {} 页 · {}",
        status,
        job.done,
        job.total,
        size(job.bytes)
    )
}

impl Ui {
    pub(super) fn choose_download(self: &Rc<Self>, book: &Book, chapters: &[Chapter]) {
        // A ListView recycles off-screen checkboxes even for long series.
        let titles = gtk::StringList::new(&[]);
        for ch in chapters {
            titles.append(&ch.label());
        }
        let selected = Rc::new(RefCell::new(vec![false; chapters.len()]));
        let factory = gtk::SignalListItemFactory::new();
        factory.connect_setup(glib::clone!(
            #[strong]
            selected,
            move |_, obj| {
                let item = obj.downcast_ref::<gtk::ListItem>().unwrap();
                let check = gtk::CheckButton::new();
                pad(&check, 8);
                item.set_child(Some(&check));
                item.set_selectable(false);
                item.set_activatable(false);
                check.connect_toggled(glib::clone!(
                    #[weak]
                    item,
                    #[strong]
                    selected,
                    move |check| {
                        if let Some(value) = selected.borrow_mut().get_mut(item.position() as usize)
                        {
                            *value = check.is_active();
                        }
                    }
                ));
            }
        ));
        factory.connect_bind(glib::clone!(
            #[strong]
            selected,
            move |_, obj| {
                let item = obj.downcast_ref::<gtk::ListItem>().unwrap();
                let check = item.child().and_downcast::<gtk::CheckButton>().unwrap();
                let title = item.item().and_downcast::<gtk::StringObject>().unwrap();
                let active = selected.borrow()[item.position() as usize];
                check.set_label(Some(&title.string()));
                check.set_active(active);
            }
        ));
        let view = gtk::ListView::new(
            Some(gtk::NoSelection::new(Some(titles.clone()))),
            Some(factory),
        );
        view.add_css_class("boxed-list");
        let scroll = gtk::ScrolledWindow::builder()
            .child(&view)
            .min_content_height(80)
            .max_content_height(320)
            .propagate_natural_height(true)
            .hscrollbar_policy(gtk::PolicyType::Never)
            .build();
        let all = gtk::CheckButton::with_label("选择全部章节");
        all.connect_toggled(glib::clone!(
            #[strong]
            selected,
            move |check| {
                selected.borrow_mut().fill(check.is_active());
                titles.items_changed(0, titles.n_items(), titles.n_items());
            }
        ));
        let box_ = gtk::Box::new(Vertical, 12);
        box_.append(&all);
        box_.append(&scroll);
        let d = dialog("下载章节", &box_, "加入队列");
        d.set_body(&book.title);
        let chapters = chapters.to_vec();
        let book = book.clone();
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await != "apply" || ui.closed.get() {
                return;
            }
            let subset: Vec<_> = chapters
                .into_iter()
                .zip(selected.borrow().iter())
                .filter_map(|(ch, active)| active.then_some(ch))
                .collect();
            if subset.is_empty() {
                ui.toast("请至少选择一个章节。");
                return;
            }
            ui.change_library(
                json!({"op":"enqueue","book":book,"chapters":subset}),
                |ui, _| {
                    let toast = adw::Toast::builder()
                        .title("已加入下载队列")
                        .button_label("查看下载")
                        .action_name("win.downloads")
                        .build();
                    ui.overlay.add_toast(toast);
                },
            );
        });
    }

    pub(super) fn downloads(self: &Rc<Self>, body: &gtk::Box, state: &Collection) {
        if !self.view_state().borrow().collection.checked_storage {
            self.view_state().borrow_mut().collection.checked_storage = true;
            self.edit(json!({"op":"library"}));
        }
        self.desk().progress.borrow_mut().clear();
        let storage = group(body, "存储空间");
        let total = state.downloads.iter().map(|job| job.bytes).sum();
        let cache = row(
            &format!("下载文件 · {}", size(total)),
            &format!("临时缓存 · {}", size(state.cache_bytes)),
        );
        let clear = gtk::Button::builder()
            .label("清理缓存")
            .valign(gtk::Align::Center)
            .build();
        let weak = Rc::downgrade(self);
        clear.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.change_library(json!({"op":"clearCache"}), |ui, _| {
                    ui.sources.images.borrow_mut().clear();
                    ui.toast("已清理缓存，书库和下载文件已保留。");
                });
            }
        });
        cache.add_suffix(&clear);
        storage.add(&cache);
        if self.desk().halted.get() {
            storage.add(&self.action(
                "重试下载队列",
                "检查磁盘空间和目录权限后继续。",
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
                "还没有下载。打开漫画详情，选择要离线阅读的章节。",
            );
            return;
        }
        let queue = group(body, "下载队列");
        let done = group(body, "离线阅读");
        queue.set_visible(state.downloads.iter().any(|j| !j.readable()));
        done.set_visible(state.downloads.iter().any(Job::readable));
        for job in &state.downloads {
            let title = format!("{} · {}", job.book.title, job.chapter.label());
            let line = row(&title, &progress(job));
            name(&line, &title);
            if job.readable() {
                let book = job.book.clone();
                let ch = job.chapter.clone();
                let play = self.tool(
                    "media-playback-start-symbolic",
                    &format!("离线阅读 {title}"),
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
                    Status::Queued => ("pause", "media-playback-pause-symbolic", "暂停下载"),
                    Status::Paused => ("resume", "media-playback-start-symbolic", "继续下载"),
                    _ => ("resume", "view-refresh-symbolic", "重试下载"),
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
                        &format!("优先下载 {title}"),
                        move |ui| ui.edit(json!({"op":"prioritize","job":id})),
                    ));
                }
            }
            let remove = if job.readable() {
                "删除下载"
            } else {
                "取消下载"
            };
            let id = job.job.clone();
            line.add_suffix(&self.tool(
                "user-trash-symbolic",
                &format!("{remove} {title}"),
                move |ui| {
                    let req = json!({"op":"cancelDownload","job":id});
                    ui.confirm(
                        &format!("{remove}？"),
                        &format!("将移除「{title}」的下载文件，保留收藏和阅读进度。"),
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

    // Commit each page before requesting the next. A terminal storage error
    // stops scheduling until the user retries. Cancellations can race a step.
    pub(super) fn run_download(self: &Rc<Self>) {
        if self.closed.get() || self.desk().downloading.get() || self.desk().halted.get() {
            return;
        }
        let Some(id) = self.snapshot().and_then(|s| s.pending()) else {
            return;
        };
        let Some(shelf) = self.sources.shelf.borrow().clone() else {
            return;
        };
        self.desk().downloading.set(true);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let req = json!({"op":"step","job":id});
            let result = gio::spawn_blocking(move || perform::<Collection>(&shelf, req))
                .await
                .unwrap_or_else(|_| Err("storage".into()));
            ui.desk().downloading.set(false);
            if ui.closed.get() {
                return;
            }
            match result {
                Ok(state) => {
                    ui.publish(state);
                    if let Some(state) = ui.snapshot() {
                        if let Some(job) = state.downloads.iter().find(|j| j.job == id) {
                            if job.status == Status::Queued {
                                if let Some(line) = ui
                                    .desk()
                                    .progress
                                    .borrow()
                                    .get(&id)
                                    .and_then(|r| r.upgrade())
                                {
                                    line.set_subtitle(&progress(job));
                                }
                            } else if matches!(ui.nav.borrow().page, Page::List(Section::Downloads))
                            {
                                ui.refresh_collection();
                            }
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
                        if matches!(ui.nav.borrow().page, Page::List(Section::Downloads)) {
                            ui.refresh_collection();
                        }
                    }
                }
            }
            ui.run_download();
        });
    }
}
