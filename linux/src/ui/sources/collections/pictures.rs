use super::*;
use crate::library::LocalPicture;

impl Ui {
    pub(in crate::ui) fn save_online_picture(self: &Rc<Self>, reading: &Reading, url: &str) {
        let book = reading.book.as_ref();
        let chapter = &reading.chapters[reading.chapter];
        self.change_library(
            json!({"op":"picture","book":book,"chapter":chapter,"page":reading.page,"url":url}),
            |ui, _| ui.toast(tr("已加入图片收藏")),
        );
    }

    pub(super) fn pictures(self: &Rc<Self>, body: &gtk::Box, state: &Collection) {
        if state.pictures.is_empty() && self.library.borrow().state.pictures.is_empty() {
            self.empty(
                body,
                Section::Pictures,
                tr("还没有收藏图片。在阅读器中点按书签按钮，或按 Ctrl+Shift+D 收藏当前页。"),
            );
            return;
        }
        let field = gtk::SearchEntry::builder()
            .placeholder_text(tr("搜索图片的书名、章节或标签"))
            .build();
        name(&field, tr("搜索图片"));
        field.set_text(&self.view_state().borrow().collection.query);
        body.append(&field);
        let results = gtk::Box::new(Vertical, 12);
        body.append(&results);
        self.filtered_pictures(&results, state);
        let weak = Rc::downgrade(self);
        field.connect_changed(move |field| {
            if let Some(ui) = weak.upgrade() {
                ui.view_state().borrow_mut().collection.query = field.text().into();
                if let Some(state) = ui.snapshot() {
                    ui.filtered_pictures(&results, &state);
                }
            }
        });
    }

    fn filtered_pictures(self: &Rc<Self>, body: &gtk::Box, state: &Collection) {
        while let Some(child) = body.first_child() {
            body.remove(&child);
        }
        let query = self
            .view_state()
            .borrow()
            .collection
            .query
            .trim()
            .to_lowercase();
        let matches = |v: &str| v.to_lowercase().contains(&query);
        let online = state
            .pictures
            .iter()
            .filter(|item| {
                matches(&item.book.title)
                    || matches(&item.book.subtitle)
                    || matches(&item.chapter.label())
                    || item.book.tags.iter().any(|tag| matches(tag))
            })
            .collect::<Vec<_>>();
        let local = self
            .library
            .borrow()
            .state
            .pictures
            .iter()
            .filter(|item| {
                matches(self.library.borrow().display_name(&item.id))
                    || matches(&item.position.location())
            })
            .cloned()
            .collect::<Vec<_>>();
        if online.is_empty() && local.is_empty() {
            body.append(&label(tr("没有符合条件的图片"), "dim-label"));
            return;
        }
        let shelf = books::flow(6, 12);
        shelf.set_min_children_per_line(2);
        let count = books::BATCH * (1 + self.nav.borrow().batch);
        for item in online.iter().take(count) {
            self.picture_card(
                &shelf,
                item,
                state.available(&item.book.work(), &item.chapter),
            );
        }
        for item in local.iter().take(count.saturating_sub(online.len())) {
            self.bookmark_card(&shelf, item);
        }
        body.append(&shelf);
        if online.len() + local.len() > count {
            let button = gtk::Button::builder()
                .label(tr("显示更多图片"))
                .halign(gtk::Align::Center)
                .build();
            let weak = Rc::downgrade(self);
            button.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.nav.borrow_mut().batch += 1;
                    ui.refresh_collection();
                }
            });
            body.append(&button);
        }
    }

    fn picture_card(self: &Rc<Self>, shelf: &gtk::FlowBox, item: &Picture, offline: bool) {
        let card = gtk::Box::new(Vertical, 6);
        let cover = self.online_cover(&item.book.key, &item.cover);
        let title = tr_format!(
            "{} · {} · 第 {} 页",
            "{} · {} · 第 {} 頁",
            "{} · {} · Page {}",
            item.book.title,
            item.chapter.label(),
            item.page + 1
        );
        let image = gtk::Button::builder()
            .css_classes(["flat", "book"])
            .child(&cover)
            .tooltip_text(&title)
            .build();
        name(
            &image,
            &tr_format!("返回原页 {title}", "返回原頁 {title}", "Go to Page {title}"),
        );
        let weak = Rc::downgrade(self);
        let book = item.book.clone();
        let chapter = item.chapter.clone();
        let page = item.page;
        image.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.open_saved(&book, Some(&chapter), Some(page), offline);
            }
        });
        card.append(&image);
        let line = label(&title, "caption");
        line.set_max_width_chars(15);
        card.append(&line);
        let source = ImageSource::Saved(item.book.key.clone(), item.cover.clone());
        let req = json!({"op":"removePicture","key":item.book.key,"id":item.book.id,"chapter":item.chapter,"page":item.page});
        let actions = self.picture_actions(&title, source, move |ui| {
            let req = req.clone();
            ui.confirm(
                tr("移除收藏图片？"),
                tr("将删除这张图片的收藏副本，下载的漫画和阅读进度会保留。"),
                tr("移除图片"),
                move |ui| {
                    ui.change_library(req, |ui, _| ui.sources.images.borrow_mut().clear());
                },
            );
        });
        card.append(&actions);
        books::append_card(shelf, &card);
    }

    fn bookmark_card(self: &Rc<Self>, shelf: &gtk::FlowBox, item: &LocalPicture) {
        use crate::comic::Index;
        let card = gtk::Box::new(Vertical, 6);
        let image = gtk::Picture::new();
        image.set_content_fit(gtk::ContentFit::Contain);
        let cover = cover::Cover::new(image.upcast_ref());
        let title = tr_format!(
            "{} · 第 {} 页",
            "{} · 第 {} 頁",
            "{} · Page {}",
            self.library.borrow().display_name(&item.id),
            item.position.page + 1
        );
        let b = gtk::Button::builder()
            .child(&cover)
            .css_classes(["flat", "book"])
            .tooltip_text(&title)
            .build();
        name(
            &b,
            &tr_format!("返回原页 {title}", "返回原頁 {title}", "Go to Page {title}"),
        );
        let mark = item.clone();
        let path = self.library.borrow().path(&item.id);
        let weak = image.downgrade();
        glib::spawn_future_local(async move {
            let result = gio::spawn_blocking(move || {
                let index = Index::open(&path, false, mark.position.key, mark.position.page)?;
                if index.missing {
                    return Err("missing_page");
                }
                index.render(&path, index.resume, 400)
            })
            .await;
            if let (Ok(Ok(pixels)), Some(image)) = (result, weak.upgrade()) {
                image.set_paintable(Some(&pixels.texture()));
            }
        });
        let mark = item.clone();
        let weak = Rc::downgrade(self);
        b.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                if !ui.library.borrow().books.contains(&mark.id) {
                    ui.warn(tr("找不到书库副本。"), false);
                    return;
                }
                let offset = ui.scroll.borrow().as_ref().map_or(0., |a| a.value());
                ui.nav.borrow_mut().open(
                    Page::Reading(mark.id.clone(), mark.position.page),
                    offset,
                    None,
                );
                ui.view_state().borrow_mut().bookmark = Some(mark.position.key.clone());
                ui.refresh();
            }
        });
        card.append(&b);
        let line = label(&title, "caption");
        line.set_max_width_chars(15);
        card.append(&line);
        let mark = item.clone();
        let source = ImageSource::Page(self.library.borrow().path(&mark.id), mark.position.clone());
        let actions = self.picture_actions(&title, source, move |ui| {
            let mark = mark.clone();
            ui.confirm(
                tr("移除图片书签？"),
                tr("这不会删除漫画文件。"),
                tr("移除书签"),
                move |ui| {
                    let result = ui
                        .library
                        .borrow_mut()
                        .save(|s| s.pictures.retain(|p| !p.matches(&mark)));
                    if let Err(msg) = result {
                        ui.warn(msg, false);
                    } else {
                        ui.refresh_collection();
                    }
                },
            );
        });
        card.append(&actions);
        books::append_card(shelf, &card);
    }
    fn picture_actions(
        self: &Rc<Self>,
        title: &str,
        image: ImageSource,
        remove: impl Fn(&Rc<Ui>) + 'static,
    ) -> gtk::Box {
        let actions = gtk::Box::new(Horizontal, 4);
        actions.set_halign(gtk::Align::Center);
        let preview = image.clone();
        actions.append(
            &self.tool("zoom-in-symbolic", tr("查看收藏原图"), move |ui| {
                ui.use_picture(preview.clone(), "preview")
            }),
        );
        actions.append(&self.tools_menu(
            &tr_format!(
                "图片操作 {title}",
                "圖片操作 {title}",
                "Image Actions {title}"
            ),
            &[
                ("save", tr("图片另存为")),
                ("copy", tr("复制图片")),
                ("remove", tr("移除收藏图片")),
            ],
            move |ui, action| {
                if action == "remove" {
                    remove(ui);
                } else {
                    ui.use_picture(image.clone(), action);
                }
            },
        ));
        actions
    }

    fn use_picture(self: &Rc<Self>, image: ImageSource, action: &str) {
        let action = action.to_owned();
        let save = action == "save";
        self.browse_job(
            false,
            move |shelf| image.load(&shelf, save),
            move |ui, result| {
                let texture = match result {
                    Ok(Pixels::Page(raster)) => raster.texture(),
                    Ok(Pixels::Original(bytes)) => {
                        let filename = if bytes.starts_with(b"\x89PNG") {
                            "page.png"
                        } else if bytes.starts_with(b"GIF8") {
                            "page.gif"
                        } else if bytes.get(8..12) == Some(b"WEBP") {
                            "page.webp"
                        } else if bytes.starts_with(b"BM") {
                            "page.bmp"
                        } else if bytes.starts_with(&[0xff, 0xd8]) {
                            "page.jpg"
                        } else {
                            "page"
                        };
                        ui.save_as(tr("图片另存为"), filename, bytes);
                        return;
                    }
                    Err(code) => {
                        ui.toast(message(&code));
                        return;
                    }
                };
                match action.as_str() {
                    "save" => ui.save_as(
                        tr("图片另存为"),
                        "page.png",
                        texture.save_to_png_bytes().to_vec(),
                    ),
                    "copy" => {
                        ui.window.clipboard().set_texture(&texture);
                        ui.toast(tr("图片已复制，可粘贴到其他应用。"));
                    }
                    _ => {
                        let picture = gtk::Picture::for_paintable(&texture);
                        picture.set_content_fit(gtk::ContentFit::Contain);
                        let view = adw::ToolbarView::new();
                        view.add_top_bar(&adw::HeaderBar::new());
                        view.set_content(Some(&picture));
                        adw::Dialog::builder()
                            .title(tr("收藏原图"))
                            .content_width(680)
                            .content_height(820)
                            .child(&view)
                            .build()
                            .present(Some(&ui.window));
                    }
                }
            },
        );
    }
}

#[derive(Clone)]
enum ImageSource {
    Page(std::path::PathBuf, library::Position),
    Saved(String, String),
}
enum Pixels {
    Page(crate::pdf::Raster),
    Original(Vec<u8>),
}
impl ImageSource {
    fn load(self, shelf: &SourceShelf, save: bool) -> Result<Pixels, String> {
        match self {
            Self::Page(path, pos) => {
                let index = crate::comic::Index::open(&path, false, pos.key, pos.page)
                    .map_err(|_| "image")?;
                if index.missing {
                    return Err("missing_page".into());
                }
                Ok(Pixels::Page(
                    index
                        .render(&path, index.resume, 2048)
                        .map_err(|_| "image")?,
                ))
            }
            Self::Saved(key, url) if save => {
                Ok(Pixels::Original(browse::image_bytes(shelf, &key, &url)?))
            }
            Self::Saved(key, url) => {
                Ok(Pixels::Page(browse::raster(shelf, &key, &url, 2048, 0, 1)?))
            }
        }
    }
}
