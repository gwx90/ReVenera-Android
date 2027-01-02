use super::*;
use crate::{
    comic,
    modules::{self, View, DAILY, RECENT, SHORTCUTS},
};

// Bound decoded textures and Poppler work, including while typing in search.
pub(super) const BATCH: usize = 24;

pub(super) fn page_caption(page: u32, total: u32) -> String {
    if total == 0 {
        return tr_format!("第 {} 页", "第 {} 頁", "Page {}", page + 1);
    }
    tr_format!(
        "第 {} 页 / {} 页",
        "第 {} 頁 / {} 頁",
        "Page {} of {}",
        page + 1,
        total
    )
}

impl Ui {
    pub(super) fn pick(self: &Rc<Self>) {
        self.open_dialog(false);
    }

    pub(super) fn retry_pick(self: &Rc<Self>) {
        self.open_dialog(self.folder_picker.get());
    }

    pub(super) fn pick_folder(self: &Rc<Self>) {
        let dialog = adw::AlertDialog::builder()
            .heading(tr("导入图片文件夹？"))
            .body(tr(
                "将所选文件夹和子目录中的图片合成一本 CBZ 漫画。子目录用作章节，原始图片会保留。",
            ))
            .close_response("cancel")
            .default_response("choose")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("choose", tr("选择文件夹"));
        dialog.set_response_appearance("choose", adw::ResponseAppearance::Suggested);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await == "choose" && !ui.closed.get() {
                ui.open_dialog(true);
            }
        });
    }

    fn open_dialog(self: &Rc<Self>, directory: bool) {
        if self.importing.replace(true) {
            return;
        }
        self.folder_picker.set(directory);
        if self.split.is_collapsed() {
            self.split.set_show_sidebar(false);
        }
        let dialog = gtk::FileDialog::builder()
            .accept_label(tr("导入"))
            .modal(true)
            .build();
        if directory {
            dialog.set_title(tr("导入图片文件夹"));
        } else {
            let filter = gtk::FileFilter::new();
            filter.set_name(Some(tr("漫画（PDF、ZIP、CBZ、7Z、CB7）")));
            for ext in library::FORMATS {
                filter.add_suffix(ext);
            }
            let filters = gio::ListStore::new::<gtk::FileFilter>();
            filters.append(&filter);
            dialog.set_title(tr("导入漫画"));
            dialog.set_filters(Some(&filters));
            dialog.set_default_filter(Some(&filter));
        }
        let generation = self.generation.get();
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let result = if directory {
                dialog
                    .select_folder_future(Some(&ui.window))
                    .await
                    .map(|file| vec![file])
            } else {
                dialog
                    .open_multiple_future(Some(&ui.window))
                    .await
                    .map(|items| {
                        (0..items.n_items())
                            .filter_map(|i| items.item(i)?.downcast::<gio::File>().ok())
                            .collect()
                    })
            };
            match result {
                Ok(files) if !files.is_empty() && !ui.closed.get() => {
                    ui.import_files(files, generation, directory).await;
                }
                Err(e)
                    if !e.matches(gtk::DialogError::Dismissed)
                        && !e.matches(gtk::DialogError::Cancelled)
                        && !ui.closed.get() =>
                {
                    ui.import_error(tr("无法打开文件，请重新选择。"), generation);
                }
                _ => (),
            }
            ui.importing.set(false);
        });
    }

    fn import_error(&self, message: &str, generation: u64) {
        if generation == self.generation.get() && self.window.visible_dialog().is_none() {
            self.warn(message, true);
        } else {
            self.toast(message);
        }
    }

    async fn import_files(
        self: &Rc<Self>,
        files: Vec<gio::File>,
        generation: u64,
        directory: bool,
    ) {
        let batch = files.len() > 1;
        let page = self.nav.borrow().page.clone();
        let progress = batch.then(|| {
            let toast = adw::Toast::new(&tr_format!(
                "正在导入 {} 个文件…",
                "正在匯入 {} 個檔案…",
                "Importing {} files…",
                files.len()
            ));
            toast.set_timeout(0);
            self.overlay.add_toast(toast.clone());
            toast
        });
        let folder = self.library.borrow().import_folder();
        let mut imported = Vec::new();
        let mut failures = Vec::new();
        // Validate one copy at a time. A large batch must not hold a decoded
        // image per selected file, or make one broken archive abort its peers.
        for (i, file) in files.into_iter().enumerate() {
            let result = if let Some(path) = file.path() {
                let folder = folder.clone();
                gio::spawn_blocking(move || {
                    if !directory && path.is_dir() {
                        return Err(tr("请使用“导入图片文件夹”选择单本漫画。"));
                    }
                    library::import(&folder, &path)
                })
                .await
                .unwrap_or(Err(tr("无法读取文件，请重新选择。")))
            } else {
                Err(tr("请选择本机可访问的漫画文件。"))
            };
            if self.closed.get() {
                return;
            }
            match result {
                Ok(book) => imported.push(book),
                Err(reason) if batch => {
                    let name = file
                        .basename()
                        .map(|name| name.to_string_lossy().into_owned())
                        .unwrap_or_else(|| {
                            tr_format!("第 {} 个文件", "第 {} 個檔案", "File {}", i + 1)
                        });
                    failures.push((name, reason));
                }
                Err(reason) => {
                    self.import_error(reason, generation);
                    return;
                }
            }
        }
        if let Some(toast) = progress {
            toast.dismiss();
        }
        if let Err(message) = self.library.borrow_mut().add_imports(&imported) {
            self.toast(message);
        }
        self.attach_imports(&imported);
        let current = self.generation.get() == generation
            && self.nav.borrow().page == page
            && self.window.visible_dialog().is_none();
        if !batch {
            if current {
                let book = &imported[0].0;
                self.details(book);
                self.read(book, "read");
            } else {
                self.toast(tr("已导入到本地漫画"));
            }
            return;
        }
        // Never recreate a reader or discard a settings draft after a batch.
        // Only the unchanged shelf/search needs new thumbnails.
        if current
            && !imported.is_empty()
            && matches!(
                page,
                Page::List(Section::Home | Section::Local | Section::Explore | Section::Favorites)
                    | Page::Search(_)
            )
        {
            let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
            self.refresh();
            self.restore_focus(None, offset);
        }
        if failures.is_empty() {
            self.toast(&tr_format!(
                "已导入 {} 本漫画",
                "已匯入 {} 本漫畫",
                "Imported {} comics",
                imported.len()
            ));
            return;
        }
        let summary = tr_format!(
            "已导入 {} 本，失败 {} 项",
            "已匯入 {} 本，失敗 {} 項",
            "Imported {} comics, {} failed",
            imported.len(),
            failures.len()
        );
        if current {
            self.import_report(&summary, &failures);
        } else {
            let toast = adw::Toast::new(&summary);
            toast.set_timeout(10);
            toast.set_button_label(Some(tr("查看详情")));
            toast.connect_button_clicked(glib::clone!(
                #[weak(rename_to=ui)]
                self,
                move |_| ui.import_report(&summary, &failures)
            ));
            self.overlay.add_toast(toast);
        }
    }

    fn import_report(&self, summary: &str, failures: &[(String, &str)]) {
        let rows = gtk::ListBox::new();
        rows.add_css_class("boxed-list");
        rows.set_selection_mode(gtk::SelectionMode::None);
        for (filename, reason) in failures {
            rows.append(
                &adw::ActionRow::builder()
                    .use_markup(false)
                    .title(filename)
                    .subtitle(*reason)
                    .build(),
            );
        }
        let scroll = gtk::ScrolledWindow::builder()
            .min_content_height(80)
            .max_content_height(288)
            .propagate_natural_height(true)
            .hscrollbar_policy(gtk::PolicyType::Never)
            .child(&rows)
            .build();
        let report = adw::AlertDialog::builder()
            .heading(summary)
            .body(tr("以下文件未导入。原件和已有书库副本均保留。"))
            .extra_child(&scroll)
            .close_response("close")
            .default_response("close")
            .build();
        report.add_response("close", tr("完成"));
        report.present(Some(&self.window));
    }

    pub(super) fn details(self: &Rc<Self>, book: &str) {
        self.navigate(Page::Details(book.into()), Some(book.into()));
    }

    pub(super) fn read(self: &Rc<Self>, book: &str, focus: &str) {
        let page = self
            .library
            .borrow()
            .state
            .pages
            .get(book)
            .map_or(0, |p| p.page);
        self.navigate(Page::Reading(book.into(), page), Some(focus.into()));
    }

    pub(super) fn favorite(self: &Rc<Self>, book: &str) {
        let result = self.library.borrow_mut().toggle(book);
        if let Err(msg) = result {
            self.warn(msg, false);
            return;
        }
        self.sync_stars();
        let saved = self.library.borrow().state.favorites.contains(book);
        if let Some(button) = self.buttons.borrow().get("star") {
            button.set_label(if saved {
                tr("取消收藏")
            } else {
                tr("加入收藏")
            });
        }
        self.toast(if saved {
            tr("已加入收藏")
        } else {
            tr("已取消收藏")
        });
        if matches!(self.nav.borrow().page, Page::List(_) | Page::Search(_)) {
            let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
            self.refresh();
            self.restore_focus(Some(book.into()), offset);
        }
    }

    pub(super) fn cover(&self, book: &str, width: i32) -> gtk::Widget {
        let picture = gtk::Picture::builder()
            .can_shrink(true)
            .content_fit(gtk::ContentFit::Cover)
            .alternative_text(tr_format!(
                "{} 封面",
                "{} 封面",
                "Cover for {}",
                self.library.borrow().display_name(book)
            ))
            .build();
        // A full-size texture must not change the grid's measurements after
        // async decoding. Reserve the same slot before and after loading.
        let frame = gtk::Overlay::new();
        if width > 0 {
            frame.set_size_request(width, width * 4 / 3);
            frame.set_valign(gtk::Align::Center);
            frame.set_halign(gtk::Align::Start);
        }
        frame.set_overflow(gtk::Overflow::Hidden);
        frame.add_css_class("cover");
        let fallback = gtk::Image::from_icon_name("image-missing-symbolic");
        fallback.set_pixel_size(28);
        fallback.add_css_class("dim-label");
        fallback.set_visible(false);
        frame.set_child(Some(&fallback));
        let reveal = gtk::Revealer::builder()
            .transition_type(gtk::RevealerTransitionType::Crossfade)
            .transition_duration(160)
            .child(&picture)
            .build();
        frame.add_overlay(&reveal);
        let path = self.library.borrow().path(book);
        // Do not keep an old page's thumbnails alive when the user navigates away.
        let weak = reveal.downgrade();
        glib::spawn_future_local(async move {
            if weak.upgrade().is_none() {
                return;
            }
            let result = gio::spawn_blocking(move || comic::cover(&path)).await;
            if let Some(reveal) = weak.upgrade() {
                if let Ok(Ok(raster)) = result {
                    picture.set_paintable(Some(&raster.texture()));
                    reveal.set_reveal_child(true);
                } else {
                    fallback.set_visible(true);
                }
            }
        });
        frame.upcast()
    }

    pub(super) fn detail_page(self: &Rc<Self>, body: &gtk::Box, book: &str) {
        let center = gtk::Box::new(Vertical, 12);
        center.set_halign(gtk::Align::Center);
        center.set_margin_top(16);
        let cover = self.cover(book, 204);
        cover.set_halign(gtk::Align::Center);
        center.append(&cover);
        let heading = label(self.library.borrow().display_name(book), "title-1");
        heading.set_max_width_chars(28);
        heading.set_xalign(0.5);
        let heading_row = gtk::Box::new(Horizontal, 6);
        heading_row.set_halign(gtk::Align::Center);
        heading_row.append(&heading);
        let edit = icon_button("document-edit-symbolic", tr("编辑书名"));
        edit.add_css_class("flat");
        edit.set_sensitive(!self.library.borrow().read_only);
        let id = book.to_owned();
        edit.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.edit_title(&id)
        ));
        heading_row.append(&edit);
        center.append(&heading_row);
        let format = book.rsplit_once('.').unwrap().1.to_ascii_uppercase();
        let subtitle = label(
            &tr_format!(
                "本地漫画 · {format}",
                "本機漫畫 · {format}",
                "Local Comic · {format}"
            ),
            "dim-label",
        );
        subtitle.set_xalign(0.5);
        center.append(&subtitle);
        let actions = gtk::Box::new(Horizontal, 12);
        actions.set_halign(gtk::Align::Center);
        let lib = self.library.borrow();
        let read = gtk::Button::with_label(&lib.state.pages.get(book).map_or_else(
            || tr("开始阅读").into(),
            |p| {
                tr_format!(
                    "继续阅读 · 第 {} 页",
                    "繼續閱讀 · 第 {} 頁",
                    "Continue Reading · Page {}",
                    p.page + 1
                )
            },
        ));
        read.add_css_class("suggested-action");
        let star = gtk::Button::with_label(if lib.state.favorites.contains(book) {
            tr("取消收藏")
        } else {
            tr("加入收藏")
        });
        let id = book.to_owned();
        read.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            #[strong]
            id,
            move |_| ui.read(&id, "read")
        ));
        star.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.favorite(&id)
        ));
        actions.append(&read);
        actions.append(&star);
        let folder = icon_button("folder-symbolic", tr("收藏到文件夹"));
        let book_id = book.to_owned();
        let weak = Rc::downgrade(self);
        folder.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.local_folder(&book_id);
            }
        });
        actions.append(&folder);
        center.append(&actions);
        if let Some(p) = lib.state.pages.get(book).filter(|p| !p.chapter.is_empty()) {
            let location = label(&p.location(), "dim-label");
            location.set_max_width_chars(26);
            location.set_xalign(0.5);
            center.append(&location);
        }
        self.management_buttons(&center, book);
        self.buttons.borrow_mut().insert("star".into(), star);
        self.buttons.borrow_mut().insert("read".into(), read);
        body.append(&center);
    }

    fn resume_card(self: &Rc<Self>, book: &str) -> gtk::Button {
        let row = gtk::Box::new(Horizontal, 16);
        let caption_for = self.history_captions();
        let (title, source) = caption_for(book);
        let lib = self.library.borrow();
        let state = &lib.state;
        let (chapter, page) = if let Some(p) = state.online.progress.get(book) {
            let avatar = adw::Avatar::new(64, Some(&title), true);
            avatar.set_size_request(90, 120);
            row.append(&avatar);
            (source, Some((p.page, p.total)))
        } else {
            let cover = self.cover(book, 90);
            cover.set_valign(gtk::Align::Center);
            row.append(&cover);
            state.pages.get(book).map_or_else(Default::default, |p| {
                (p.location(), Some((p.page, p.total)))
            })
        };
        let info = gtk::Box::new(Vertical, 7);
        info.set_hexpand(true);
        info.set_valign(gtk::Align::Center);
        let reading = gtk::Box::new(Horizontal, 6);
        let glyph = gtk::Image::from_icon_name("media-playback-start-symbolic");
        reading.append(&glyph);
        reading.append(&label(tr("继续阅读"), "heading"));
        reading.add_css_class("accent");
        info.append(&reading);
        info.append(&label(&title, "title-2"));
        if !chapter.is_empty() {
            info.append(&label(&chapter, "dim-label"));
        }
        let mut location = String::new();
        if let Some((page, total)) = page {
            location = page_caption(page, total);
            info.append(&label(&location, "dim-label"));
            if total > 0 {
                let progress = gtk::ProgressBar::new();
                progress.set_fraction((f64::from(page) + 1.) / f64::from(total));
                info.append(&progress);
            }
        }
        row.append(&info);
        row.append(&gtk::Image::from_icon_name("go-next-symbolic"));
        let button = gtk::Button::builder()
            .child(&row)
            .css_classes(["card", "resume"])
            .build();
        name(
            &button,
            &tr_format!(
                "继续阅读，{}，{}",
                "繼續閱讀，{}，{}",
                "Continue Reading, {}, {}",
                title,
                location
            ),
        );
        let id = book.to_owned();
        button.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.resume_history(&id)
        ));
        self.buttons
            .borrow_mut()
            .insert("resume".into(), button.clone());
        button
    }

    fn shortcut(self: &Rc<Self>, section: Section) -> gtk::Button {
        let (_, title, icon) = section.item();
        let content = gtk::Box::new(Horizontal, 8);
        content.set_halign(gtk::Align::Center);
        let glyph = gtk::Image::from_icon_name(icon);
        glyph.set_pixel_size(18);
        glyph.add_css_class("accent");
        content.append(&glyph);
        let text = label(title, "heading");
        text.set_xalign(0.5);
        content.append(&text);
        let lib = self.library.borrow();
        let count = match section {
            Section::Local => Some(lib.books.len()),
            Section::History => Some(lib.recent().len()),
            _ => None,
        };
        if let Some(n) = count {
            content.append(&label(&n.to_string(), "dim-label"));
        }
        let button = gtk::Button::builder()
            .child(&content)
            .css_classes(["action-tile"])
            .hexpand(true)
            .build();
        name(
            &button,
            &count.map_or_else(
                || title.to_string(),
                |n| tr_format!("{title}，{n} 本", "{title}，{n} 本", "{title}, {n} comics"),
            ),
        );
        if matches!(section, Section::Updates | Section::Pictures) {
            self.collection_shortcut(section, &button, &content);
        }
        button.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.select(section)
        ));
        button
    }

    pub(super) fn link(self: &Rc<Self>, body: &gtk::Box, section: Section) {
        let row = adw::ActionRow::builder()
            .title(section.item().1)
            .activatable(true)
            .build();
        row.add_prefix(&gtk::Image::from_icon_name(section.item().2));
        row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
        row.connect_activated(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.select(section)
        ));
        let list = gtk::ListBox::new();
        list.add_css_class("boxed-list");
        list.set_selection_mode(gtk::SelectionMode::None);
        list.append(&row);
        body.append(&list);
    }

    pub(super) fn empty(&self, body: &gtk::Box, section: Section, text: &str) {
        let (_, title, icon) = section.item();
        let status = adw::StatusPage::builder()
            .title(title)
            .description(text)
            .icon_name(icon)
            .build();
        body.append(&status);
    }

    pub(super) fn home(self: &Rc<Self>, body: &gtk::Box) {
        let lib = self.library.borrow();
        let modules = lib.state.layout.visible();
        let toolbar = gtk::Box::new(Horizontal, 12);
        let heading = label(tr("我的书库"), "title-1");
        heading.set_hexpand(true);
        toolbar.append(&heading);
        let edit = gtk::Button::builder()
            .label(tr("自定义首页"))
            .action_name("win.settings")
            .build();
        toolbar.append(&edit);
        body.append(&toolbar);
        let catalog = modules
            .iter()
            .any(|key| {
                lib.state
                    .layout
                    .modules
                    .get(key)
                    .is_some_and(|c| c.online.is_some())
            })
            .then(|| self.sources.state())
            .flatten();
        for module in &modules {
            if module == SHORTCUTS {
                let shortcuts = flow(4, 12);
                self.split
                    .bind_property("collapsed", &shortcuts, "max-children-per-line")
                    .transform_to(|_, narrow: bool| Some(if narrow { 2u32 } else { 4u32 }))
                    .sync_create()
                    .build();
                for section in [
                    Section::Local,
                    Section::History,
                    Section::Updates,
                    Section::Pictures,
                ] {
                    let button = self.shortcut(section);
                    button.set_width_request(112);
                    append_card(&shortcuts, &button);
                }
                body.append(&shortcuts);
            } else if module == RECENT {
                if let Some(last) = lib.recent().first() {
                    body.append(&self.resume_card(last));
                }
            } else {
                let slot = gtk::Box::new(Vertical, 12);
                body.append(&slot);
                self.suggestions(&slot, module, catalog.as_ref());
            }
        }
        if modules.is_empty() {
            body.append(&label(tr("已隐藏所有首页模块"), "dim-label"));
        }
        if !lib.books.is_empty() {
            let heading = gtk::Box::new(Horizontal, 12);
            let shelf_title = label(tr("本地书架"), "title-2");
            shelf_title.set_hexpand(true);
            heading.append(&shelf_title);
            heading.append(&label(
                &tr_format!("{} 本", "{} 本", "{} comics", lib.books.len()),
                "dim-label",
            ));
            if lib.books.len() > 8 {
                let all = gtk::Button::with_label(tr("查看全部"));
                all.add_css_class("flat");
                all.connect_clicked(glib::clone!(
                    #[weak(rename_to=ui)]
                    self,
                    move |_| ui.select(Section::Local)
                ));
                heading.append(&all);
            }
            body.append(&heading);
        }
        self.books(
            body,
            lib.books.iter().take(8).cloned().collect(),
            tr("从一本漫画开始"),
            true,
        );
    }

    fn book_menu(self: &Rc<Self>, button: &gtk::Button, book: &str) {
        let id = book.to_owned();
        let popup = glib::clone!(
            #[weak(rename_to=ui)]
            self,
            #[weak]
            button,
            move |point: Option<gdk::Rectangle>| {
                button.grab_focus();
                let model = gio::Menu::new();
                let actions = gio::SimpleActionGroup::new();
                let state = &ui.library.borrow().state;
                let star = if state.favorites.contains(&id) {
                    tr("取消收藏")
                } else {
                    tr("加入收藏")
                };
                let read = if state.pages.contains_key(&id) {
                    tr("继续阅读")
                } else {
                    tr("开始阅读")
                };
                let mut items = vec![("details", tr("查看详情")), ("read", read), ("star", star)];
                if state.pages.contains_key(&id) {
                    items.push(("forget", tr("清除阅读记录")));
                }
                items.push(("rename", tr("编辑书名")));
                items.push(("delete", tr("删除书库副本")));
                for (key, title) in items {
                    let action = gio::SimpleAction::new(key, None);
                    action.connect_activate(glib::clone!(
                        #[weak]
                        ui,
                        #[strong]
                        id,
                        move |_, _| match key {
                            "details" => ui.details(&id),
                            "read" => ui.read(&id, &id),
                            "star" => ui.favorite(&id),
                            "rename" => ui.edit_title(&id),
                            "forget" => ui.confirm_removal(Some(&id), false),
                            _ => ui.confirm_removal(Some(&id), true),
                        }
                    ));
                    actions.add_action(&action);
                    model.append(Some(title), Some(&format!("book.{key}")));
                }
                let menu = gtk::PopoverMenu::from_model(Some(&model));
                menu.insert_action_group("book", Some(&actions));
                menu.set_parent(&button);
                menu.set_pointing_to(point.as_ref());
                menu.connect_closed(|p| {
                    // GTK closes the popover before dispatching its menu action.
                    let menu = p.clone();
                    let parent = p.parent();
                    glib::idle_add_local_once(move || {
                        if parent.is_some() {
                            menu.unparent();
                        }
                    });
                });
                ui.menu.set(Some(&menu));
                menu.popup();
            }
        );
        let click = gtk::GestureClick::new();
        click.set_button(gdk::BUTTON_SECONDARY);
        let right_click = popup.clone();
        click.connect_pressed(move |_, _, x, y| {
            right_click(Some(gdk::Rectangle::new(x as i32, y as i32, 1, 1)));
        });
        button.add_controller(click);
        let keys = gtk::EventControllerKey::new();
        keys.connect_key_pressed(move |_, key, _, modifiers| {
            if key == gdk::Key::Menu
                || (key == gdk::Key::F10 && modifiers.contains(gdk::ModifierType::SHIFT_MASK))
            {
                popup(None);
                return glib::Propagation::Stop;
            }
            glib::Propagation::Proceed
        });
        button.add_controller(keys);
    }

    pub(super) fn books(
        self: &Rc<Self>,
        body: &gtk::Box,
        books: Vec<String>,
        empty: &str,
        import: bool,
    ) {
        if books.is_empty() {
            let mut builder = adw::StatusPage::builder().title(empty);
            if import {
                let artwork = gio::MemoryInputStream::from_bytes(&glib::Bytes::from_static(
                    include_bytes!("../../assets/first-book.svg"),
                ));
                builder = match gtk::gdk_pixbuf::Pixbuf::from_stream_at_scale(
                    &artwork,
                    384,
                    320,
                    true,
                    gio::Cancellable::NONE,
                ) {
                    Ok(pixels) => builder.paintable(&gdk::Texture::for_pixbuf(&pixels)),
                    Err(_) => builder.icon_name("user-bookmarks-symbolic"),
                };
                let button = gtk::Button::builder()
                    .label(tr("导入漫画"))
                    .action_name("win.open")
                    .halign(gtk::Align::Center)
                    .css_classes(["suggested-action", "pill"])
                    .build();
                builder = builder
                    .description(tr(
                        "可一次选择多本 PDF、ZIP、CBZ、7Z 或 CB7 漫画，离线阅读并保存进度。",
                    ))
                    .child(&button);
            } else {
                builder = builder.icon_name("system-search-symbolic");
            }
            body.append(&builder.build());
            return;
        }
        let pages = books.len().div_ceil(BATCH);
        let batch = self.nav.borrow().batch.min(pages - 1);
        if pages > 1 {
            let bar = gtk::Box::new(Horizontal, 12);
            bar.set_halign(gtk::Align::Center);
            let prev = icon_button("go-previous-symbolic", tr("上一批漫画"));
            let next = icon_button("go-next-symbolic", tr("下一批漫画"));
            prev.set_sensitive(batch > 0);
            next.set_sensitive(batch + 1 < pages);
            for (button, target) in [(&prev, batch.saturating_sub(1)), (&next, batch + 1)] {
                button.connect_clicked(glib::clone!(
                    #[weak(rename_to=ui)]
                    self,
                    move |_| {
                        ui.nav.borrow_mut().batch = target;
                        ui.refresh();
                    }
                ));
            }
            bar.append(&prev);
            bar.append(&label(&format!("{} / {pages}", batch + 1), "book-status"));
            bar.append(&next);
            body.append(&bar);
        }
        let shelf = flow(6, 12);
        shelf.set_min_children_per_line(2);
        let lib = self.library.borrow();
        let caption_for = self.history_captions();
        for book in books.into_iter().skip(batch * BATCH).take(BATCH) {
            let card = gtk::Box::new(Vertical, 6);
            card.set_valign(gtk::Align::Start);
            if let Some(p) = lib.state.online.progress.get(&book) {
                let (title, source) = caption_for(&book);
                card.append(&cover::Cover::initials(&title));
                let caption = page_caption(p.page, p.total);
                for (text, style) in [
                    (&title, "heading"),
                    (&source, "dim-label"),
                    (&caption, "caption"),
                ] {
                    let line = label(text, style);
                    line.set_max_width_chars(12);
                    card.append(&line);
                }
                let button = gtk::Button::builder()
                    .css_classes(["flat", "book"])
                    .child(&card)
                    .tooltip_text(&title)
                    .build();
                name(
                    &button,
                    &tr_format!(
                        "继续阅读，{title}，{source}，{caption}",
                        "繼續閱讀，{title}，{source}，{caption}",
                        "Continue Reading, {title}, {source}, {caption}"
                    ),
                );
                self.buttons
                    .borrow_mut()
                    .insert(book.clone(), button.clone());
                button.connect_clicked(glib::clone!(
                    #[weak(rename_to=ui)]
                    self,
                    move |_| ui.resume_history(&book)
                ));
                append_card(&shelf, &button);
                continue;
            }
            card.append(&cover::Cover::new(&self.cover(&book, 0)));
            let line = gtk::Box::new(Horizontal, 4);
            let text = label(lib.display_name(&book), "heading");
            text.set_hexpand(true);
            text.set_max_width_chars(8);
            line.append(&text);
            let saved = lib.state.favorites.contains(&book);
            if saved {
                let star = gtk::Image::from_icon_name("starred-symbolic");
                star.add_css_class("accent");
                line.append(&star);
            }
            card.append(&line);
            let caption = lib.state.pages.get(&book).map_or_else(
                || tr("本地漫画").into(),
                |p| {
                    tr_format!(
                        "第 {} 页 / {} 页",
                        "第 {} 頁 / {} 頁",
                        "Page {} of {}",
                        p.page + 1,
                        p.total
                    )
                },
            );
            if lib.state.pages.contains_key(&book) {
                let progress = label(&caption, "caption");
                progress.add_css_class("dim-label");
                card.append(&progress);
            }
            let button = gtk::Button::builder()
                .css_classes(["flat", "book"])
                .child(&card)
                .tooltip_text(lib.display_name(&book))
                .build();
            name(
                &button,
                &tr_format!(
                    "打开 {}，{caption}{}",
                    "打開 {}，{caption}{}",
                    "Open {}, {caption}{}",
                    lib.display_name(&book),
                    if saved { tr("，已收藏") } else { "" }
                ),
            );
            self.book_menu(&button, &book);
            self.buttons
                .borrow_mut()
                .insert(book.clone(), button.clone());
            button.connect_clicked(glib::clone!(
                #[weak(rename_to=ui)]
                self,
                move |_| ui.details(&book)
            ));
            append_card(&shelf, &button);
        }
        body.append(&shelf);
    }
}

// FlowBox normally gives each cell its own focus stop. In an unselectable
// grid the child controls already handle activation and announce their names.
pub(super) fn append_card(grid: &gtk::FlowBox, content: &impl IsA<gtk::Widget>) {
    let cell = gtk::FlowBoxChild::builder()
        .focusable(false)
        .child(content)
        .build();
    grid.append(&cell);
}

pub(super) fn flow(max: u32, spacing: u32) -> gtk::FlowBox {
    gtk::FlowBox::builder()
        .selection_mode(gtk::SelectionMode::None)
        .homogeneous(true)
        .min_children_per_line(1)
        .max_children_per_line(max)
        .row_spacing(spacing)
        .column_spacing(spacing)
        .css_classes(["book-grid"])
        .build()
}

// Date in the user's civil time zone, including the offset at the instant
// of the lookup. Lining up Unix timestamps alone shifts the day near midnight.
fn civil_day(now: &glib::DateTime) -> i32 {
    (now.to_unix() + now.utc_offset().as_seconds()).div_euclid(86_400) as i32
}

pub(super) enum HomeItem {
    Local(String),
    Online(Rc<crate::browse::Book>, Option<String>),
}

// Keep only the keys of the last displayed batch. The candidate pool can
// change between renders after filtering, page loads or source refreshes.
#[derive(Clone)]
pub(super) struct DailyBatch {
    day: i32,
    index: i32,
    access: revenera_core::ModuleAccess,
    previous: Vec<revenera_core::RuleBookKey>,
}

impl DailyBatch {
    fn next(
        day: i32,
        index: i32,
        access: &revenera_core::ModuleAccess,
        cards: &[HomeItem],
    ) -> Self {
        let previous = cards
            .iter()
            .filter_map(|item| match item {
                HomeItem::Online(book, _) => Some(revenera_core::RuleBookKey {
                    source_key: book.key.clone(),
                    id: book.id.clone(),
                }),
                HomeItem::Local(_) => None,
            })
            .collect();
        Self {
            day,
            index: index.checked_add(1).unwrap_or(0),
            access: access.clone(),
            previous,
        }
    }

    pub(super) fn previous(
        &self,
        day: i32,
        access: &revenera_core::ModuleAccess,
    ) -> Vec<revenera_core::RuleBookKey> {
        if self.day == day && &self.access == access {
            self.previous.clone()
        } else {
            vec![]
        }
    }
}

impl Ui {
    pub(super) fn home_permits(&self, access: &revenera_core::ModuleAccess, action: &str) -> bool {
        let catalog = access
            .capability
            .starts_with("online.")
            .then(|| self.sources.state())
            .flatten();
        let installed = catalog.as_ref().map_or(&[][..], |s| s.items.as_slice());
        !self.closed.get()
            && !self.privacy.hidden()
            && self.library.borrow().state.layout.permits(
                access,
                action,
                self.nav.borrow().page != Page::List(Section::Home),
                installed,
            )
    }

    pub(super) fn daily_offset(&self) -> (i32, i32) {
        let day = glib::DateTime::now_local().map_or(0, |d| civil_day(&d));
        let batch = self
            .daily_batch
            .borrow()
            .as_ref()
            .filter(|saved| saved.day == day)
            .map_or(0, |saved| saved.index);
        (day, batch)
    }

    pub(super) fn suggestions(
        self: &Rc<Self>,
        body: &gtk::Box,
        key: &str,
        catalog: Option<&crate::sources::State>,
    ) {
        while let Some(child) = body.first_child() {
            body.remove(&child);
        }
        let lib = self.library.borrow();
        let config = &lib.state.layout.modules[key];
        let name = modules::title(key, config.online.is_some());
        let installed = catalog.map_or(&[][..], |state| state.items.as_slice());
        let origins = config
            .online
            .as_ref()
            .and_then(|online| online.sources(installed));
        let source = origins.as_ref().and_then(|list| list.first().copied());
        let origin = if let Some(online) = &config.online {
            let source_name = origins.as_ref().map_or_else(
                || online.key.clone(),
                |items| {
                    items
                        .iter()
                        .map(|s| s.name.as_str())
                        .collect::<Vec<_>>()
                        .join(" · ")
                },
            );
            let period = source.and_then(|s| {
                if key == DAILY {
                    let nav = self.nav.borrow();
                    let view = nav.browse.borrow();
                    let saved = view.home.get(key)?;
                    if !lib
                        .state
                        .layout
                        .permits(&saved.access, "read", false, installed)
                    {
                        return None;
                    }
                    saved
                        .channels
                        .iter()
                        .find(|c| c.id == saved.feed.channel)
                        .map(|c| c.title.clone())
                } else {
                    s.periods()
                        .find(|(id, _)| *id == online.period)
                        .map(|(_, title)| title.to_owned())
                }
            });
            period.map_or_else(
                || source_name.clone(),
                |title| format!("{source_name} · {title}"),
            )
        } else {
            config.source.title().to_string()
        };
        let heading = gtk::Box::new(Horizontal, 6);
        let title = label(&format!("{name} · {origin}"), "title-2");
        title.set_hexpand(true);
        heading.append(&title);
        body.append(&heading);
        let (day, batch) = self.daily_offset();
        if let Some(online) = &config.online {
            if let Some(live) = source.filter(|_| config.authorized()) {
                if key != DAILY && !live.granted {
                    body.append(&label(
                        tr("还需在「发现」中允许此漫画源读取排行榜。"),
                        "dim-label",
                    ));
                    self.link(body, Section::Explore);
                    return;
                }
                if let Some(access) = lib
                    .state
                    .layout
                    .access(key, installed)
                    .filter(|a| lib.state.layout.permits(a, "read", false, installed))
                {
                    self.online_suggestions(
                        body,
                        &heading,
                        access,
                        online,
                        origins.as_deref().unwrap_or_default(),
                        config.limit,
                    );
                    return;
                }
            }
        } else if let Some(modules::Suggestions {
            access,
            books,
            more,
        }) = lib.suggestions(key, day, batch)
        {
            self.module_cards(
                body,
                &heading,
                access,
                books.into_iter().map(HomeItem::Local).collect(),
                more,
            );
            return;
        }
        let grant = gtk::Button::builder()
            .label(tr("前往设置授权"))
            .action_name("win.settings")
            .build();
        heading.append(&grant);
        if config.online.is_some() && source.is_none() {
            body.append(&label(tr("原漫画源不可用，请重新选择"), "dim-label"));
        } else {
            body.append(&label(
                &tr_format!("{name} 未授权", "{name} 未授權", "{name} needs permission"),
                "dim-label",
            ));
        }
    }

    pub(super) fn module_cards(
        self: &Rc<Self>,
        body: &gtk::Box,
        heading: &gtk::Box,
        access: revenera_core::ModuleAccess,
        books: Vec<HomeItem>,
        more: bool,
    ) {
        let key = access.instance.as_str();
        let lib = self.library.borrow();
        let config = &lib.state.layout.modules[key];
        let name = modules::title(key, config.online.is_some());
        let (day, batch) = self.daily_offset();
        if books.is_empty() {
            body.append(&label(tr("所选来源暂无符合条件的漫画"), "dim-label"));
            return;
        }
        if more {
            let next = DailyBatch::next(day, batch, &access, &books);
            let shuffle = icon_button("view-refresh-symbolic", tr("换一批推荐"));
            shuffle.connect_clicked(glib::clone!(
                #[weak(rename_to=ui)]
                self,
                #[strong]
                access,
                move |button| {
                    if button.root().is_none() || !ui.home_permits(&access, "refresh") {
                        return;
                    }
                    let offset = ui.scroll.borrow().as_ref().map_or(0., |a| a.value());
                    ui.daily_batch.replace(Some(next.clone()));
                    ui.refresh();
                    ui.restore_focus(Some("refresh".into()), offset);
                }
            ));
            self.buttons
                .borrow_mut()
                .insert("refresh".into(), shuffle.clone());
            heading.append(&shuffle);
        }
        let grid = flow(4, 12);
        let list = gtk::ListBox::new();
        list.add_css_class("boxed-list");
        list.set_selection_mode(gtk::SelectionMode::None);
        let carousel = adw::Carousel::new();
        carousel.set_allow_mouse_drag(true);
        for (i, item) in books.iter().enumerate() {
            let cover = config.view == View::Grid;
            let card = gtk::Box::new(if cover { Vertical } else { Horizontal }, 12);
            let (text, progress, focus, target, active) = match item {
                HomeItem::Local(book) => {
                    if cover {
                        card.append(&cover::Cover::new(&self.cover(book, 0)));
                    } else {
                        card.append(&self.cover(
                            book,
                            if config.view == View::Carousel {
                                96
                            } else {
                                48
                            },
                        ));
                    }
                    let progress = if key == DAILY {
                        lib.state.pages.get(book).map_or_else(
                            || tr("未读").to_string(),
                            |p| {
                                tr_format!(
                                    "第 {} 页 / {} 页",
                                    "第 {} 頁 / {} 頁",
                                    "Page {} of {}",
                                    p.page + 1,
                                    p.total
                                )
                            },
                        )
                    } else {
                        tr_format!(
                            "已打开 {} 次",
                            "已打開 {} 次",
                            "Opened {} times",
                            lib.opens(book)
                        )
                    };
                    (
                        lib.display_name(book),
                        progress,
                        format!("{key}/{book}"),
                        Page::Details(book.clone()),
                        true,
                    )
                }
                HomeItem::Online(book, origin) => {
                    if cover {
                        card.append(&self.online_cover(&book.key, &book.cover));
                    } else {
                        let width = if config.view == View::Carousel {
                            96
                        } else {
                            48
                        };
                        // The adaptive grid cover negotiates height from available
                        // width. Rows and carousel cards instead reserve a fixed slot.
                        let frame = gtk::Overlay::builder()
                            .width_request(width)
                            .height_request(width * 4 / 3)
                            .valign(gtk::Align::Center)
                            .overflow(gtk::Overflow::Hidden)
                            .build();
                        frame.add_overlay(&self.online_stack(&book.key, &book.cover));
                        card.append(&frame);
                    }
                    let work = book.work();
                    (
                        book.title.as_str(),
                        match origin {
                            Some(name) if book.subtitle.is_empty() => name.clone(),
                            Some(name) => format!("{name} · {}", book.subtitle),
                            None => book.subtitle.clone(),
                        },
                        format!("{key}/{}", work.identity()),
                        Page::Online(work),
                        book.details,
                    )
                }
            };
            let text = if key == DAILY {
                text.into()
            } else {
                format!("{}   {text}", i + 1)
            };
            let info = gtk::Box::new(Vertical, 6);
            info.set_valign(gtk::Align::Center);
            info.set_hexpand(true);
            let name_label = label(&text, "heading");
            name_label.set_max_width_chars(12);
            info.append(&name_label);
            if !progress.is_empty() {
                let caption = label(&progress, "dim-label");
                caption.set_max_width_chars(16);
                info.append(&caption);
            }
            card.append(&info);
            let button = gtk::Button::builder().child(&card).hexpand(true).build();
            super::name(&button, &format!("{name}，{text}，{progress}"));
            self.buttons
                .borrow_mut()
                .insert(focus.clone(), button.clone());
            button.set_sensitive(active);
            button.connect_clicked(glib::clone!(
                #[weak(rename_to=ui)]
                self,
                #[strong]
                access,
                move |button| {
                    if button.root().is_some()
                        && ui.home_permits(&access, "open-details")
                        && !matches!(&target,Page::Details(id) if !ui.library.borrow().books.contains(id))
                    {
                        ui.navigate(target.clone(), Some(focus.clone()));
                    }
                }
            ));
            match config.view {
                View::Grid => {
                    button.set_css_classes(&["flat", "book"]);
                    append_card(&grid, &button);
                }
                View::List => {
                    button.add_css_class("flat");
                    list.append(&button);
                }
                View::Carousel => {
                    button.add_css_class("card");
                    pad(&card, 12);
                    carousel.append(&button);
                }
            }
        }
        match config.view {
            View::Grid => body.append(&grid),
            View::List => body.append(&list),
            View::Carousel => {
                body.append(&carousel);
                if books.len() > 1 {
                    let dots = adw::CarouselIndicatorDots::new();
                    dots.set_carousel(Some(&carousel));
                    body.append(&dots);
                    for (title, icon, delta) in [
                        (tr("上一项"), "go-previous-symbolic", -1.),
                        (tr("下一项"), "go-next-symbolic", 1.),
                    ] {
                        let button = icon_button(icon, &format!("{name}{title}"));
                        button.connect_clicked(glib::clone!(
                            #[weak]
                            carousel,
                            #[weak(rename_to=ui)]
                            self,
                            #[strong]
                            access,
                            move |button| {
                                if button.root().is_none() || !ui.home_permits(&access, "read") {
                                    return;
                                }
                                let n = f64::from(carousel.n_pages());
                                let target =
                                    (carousel.position().round() + delta).rem_euclid(n) as u32;
                                carousel.scroll_to(&carousel.nth_page(target), true);
                            }
                        ));
                        heading.append(&button);
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod home_tests {
    use super::*;

    #[test]
    fn daily_refresh_tracks_last_displayed_origin_keys_until_the_next_batch() {
        let mut access = revenera_core::ModuleAccess {
            instance: DAILY.into(),
            revision: "granted".into(),
            capability: "online.daily".into(),
            scope: "A".into(),
            enabled: true,
            granted: true,
            actions: vec!["refresh".into()],
        };
        let card = |origin: &str| {
            HomeItem::Online(
                Rc::new(crate::browse::Book {
                    key: origin.into(),
                    id: "007".into(),
                    ..Default::default()
                }),
                None,
            )
        };
        let first = DailyBatch::next(20_000, 0, &access, &[card("A"), card("B")]);
        let seen = first.previous(20_000, &access);
        assert_eq!(seen.len(), 2);
        assert_eq!(seen, first.previous(20_000, &access));
        assert_ne!(seen[0], seen[1]);
        let next = DailyBatch::next(20_000, first.index, &access, &[card("B")]);
        assert_eq!(next.previous(20_000, &access), [seen[1].clone()]);
        assert!(next.previous(20_001, &access).is_empty());
        access.revision = "regranted".into();
        assert!(next.previous(20_000, &access).is_empty());
    }

    #[test]
    fn civil_rotation_uses_local_dates_through_year_changes() {
        for (instant, day) in [
            ("2024-10-04T00:01:00+08:00", 20_000),
            ("2024-10-04T23:59:59-07:00", 20_000),
            ("1969-12-31T23:59:59-01:00", -1),
            ("1970-01-01T00:00:00+01:00", 0),
        ] {
            assert_eq!(
                civil_day(&glib::DateTime::from_iso8601(instant, None).unwrap()),
                day
            );
        }
    }
}
