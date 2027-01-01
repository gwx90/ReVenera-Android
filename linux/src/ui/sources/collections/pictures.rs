use super::*;
use crate::library::LocalPicture;

impl Ui {
    pub(in crate::ui) fn save_online_picture(self: &Rc<Self>, reading: &Reading, url: &str) {
        let book = Book {
            key: reading.work.key.clone(),
            id: reading.work.id.clone(),
            title: reading.title.clone(),
            details: true,
            ..Book::default()
        };
        let chapter = &reading.chapters[reading.chapter];
        self.change_library(
            json!({"op":"picture","book":book,"chapter":chapter,"page":reading.page,"url":url}),
            |ui, _| ui.toast("已加入图片收藏"),
        );
    }

    pub(super) fn pictures(self: &Rc<Self>, body: &gtk::Box, state: &Collection) {
        let local = self.library.borrow().state.pictures.clone();
        if state.pictures.is_empty() && local.is_empty() {
            self.empty(
                body,
                Section::Pictures,
                "还没有收藏图片。在阅读器中点按书签按钮，或按 Ctrl+Shift+D 收藏当前页。",
            );
            return;
        }
        let shelf = books::flow(6, 12);
        shelf.set_min_children_per_line(2);
        let count = books::BATCH * (1 + self.nav.borrow().batch);
        for item in state.pictures.iter().take(count) {
            self.picture_card(
                &shelf,
                item,
                state.available(&item.book.work(), &item.chapter),
            );
        }
        for item in local
            .iter()
            .take(count.saturating_sub(state.pictures.len()))
        {
            self.bookmark_card(&shelf, item);
        }
        body.append(&shelf);
        if state.pictures.len() + local.len() > count {
            let button = gtk::Button::builder()
                .label("显示更多图片")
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
        let title = format!(
            "{} · {} · 第 {} 页",
            item.book.title,
            item.chapter.label(),
            item.page + 1
        );
        let image = gtk::Button::builder()
            .css_classes(["flat", "book"])
            .child(&cover)
            .tooltip_text(&title)
            .build();
        name(&image, &format!("返回原页 {title}"));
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
        let actions = gtk::Box::new(Horizontal, 6);
        actions.set_halign(gtk::Align::Center);
        let key = item.book.key.clone();
        let url = item.cover.clone();
        actions.append(&self.tool("zoom-in-symbolic", "查看收藏原图", move |ui| {
            let (key, url) = (key.clone(), url.clone());
            ui.browse_job(
                false,
                move |shelf| browse::raster(&shelf, &key, &url, 2048, 0, 1),
                |ui, result| {
                    let raster = match result {
                        Ok(data) => data,
                        Err(code) => {
                            ui.toast(message(&code));
                            return;
                        }
                    };
                    let picture = gtk::Picture::for_paintable(&raster.texture());
                    picture.set_content_fit(gtk::ContentFit::Contain);
                    let view = adw::ToolbarView::new();
                    view.add_top_bar(&adw::HeaderBar::new());
                    view.set_content(Some(&picture));
                    let d = adw::Dialog::builder()
                        .title("收藏原图")
                        .content_width(680)
                        .content_height(820)
                        .child(&view)
                        .build();
                    d.present(Some(&ui.window));
                },
            );
        }));
        let req = json!({"op":"removePicture","key":item.book.key,"id":item.book.id,"chapter":item.chapter,"page":item.page});
        actions.append(
            &self.tool("user-trash-symbolic", "移除收藏图片", move |ui| {
                let req = req.clone();
                ui.confirm(
                    "移除收藏图片？",
                    "将删除这张图片的收藏副本，下载的漫画和阅读进度会保留。",
                    "移除图片",
                    move |ui| {
                        ui.change_library(req, |ui, _| ui.sources.images.borrow_mut().clear());
                    },
                );
            }),
        );
        card.append(&actions);
        shelf.append(&card);
    }

    fn bookmark_card(self: &Rc<Self>, shelf: &gtk::FlowBox, item: &LocalPicture) {
        use crate::comic::Index;
        let card = gtk::Box::new(Vertical, 6);
        let image = gtk::Picture::new();
        image.set_content_fit(gtk::ContentFit::Contain);
        let cover = cover::Cover::new(image.upcast_ref());
        let title = format!(
            "{} · 第 {} 页",
            self.library.borrow().display_name(&item.id),
            item.position.page + 1
        );
        let b = gtk::Button::builder()
            .child(&cover)
            .css_classes(["flat", "book"])
            .tooltip_text(&title)
            .build();
        name(&b, &format!("返回原页 {title}"));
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
                    ui.warn("找不到书库副本。", false);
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
        let remove = self.tool("user-trash-symbolic", "移除图片书签", move |ui| {
            let mark = mark.clone();
            ui.confirm(
                "移除图片书签？",
                "这不会删除漫画文件。",
                "移除书签",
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
        remove.set_halign(gtk::Align::Center);
        card.append(&remove);
        shelf.append(&card);
    }
}
