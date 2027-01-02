use super::*;

impl Ui {
    // Session image references are opaque. Only the core can resolve a cover,
    // a thumbnail or a page, with the same source and credentials that issued it.
    pub(in crate::ui) fn online_cover(self: &Rc<Self>, key: &str, url: &str) -> cover::Cover {
        cover::Cover::new(self.online_stack(key, url).upcast_ref())
    }

    pub(in crate::ui) fn online_stack(self: &Rc<Self>, key: &str, url: &str) -> gtk::Stack {
        let slot = gtk::Stack::builder()
            .overflow(gtk::Overflow::Hidden)
            .transition_type(gtk::StackTransitionType::Crossfade)
            .css_classes(["card"])
            .build();
        let cover = slot.clone();
        let fallback = gtk::Image::from_icon_name("image-missing-symbolic");
        fallback.add_css_class("dim-label");
        slot.add_child(&fallback);
        if url.is_empty() {
            return cover;
        }
        let id = (key.to_owned(), url.to_owned());
        let show = move |image: &gdk::MemoryTexture| {
            let picture = gtk::Picture::for_paintable(image);
            picture.set_content_fit(gtk::ContentFit::Contain);
            slot.add_child(&picture);
            slot.set_visible_child(&picture);
        };
        if let Some((_, texture)) = self.sources.images.borrow().iter().find(|(k, _)| k == &id) {
            show(texture);
            return cover;
        }
        let (key, url) = id.clone();
        self.browse_job(
            true,
            move |shelf| browse::raster(&shelf, &key, &url, 400, 0, 1),
            move |ui, result| {
                if let Ok(image) = result {
                    let texture = image.texture();
                    show(&texture);
                    let mut cache = ui.sources.images.borrow_mut();
                    if cache.len() >= 32 {
                        cache.pop_front();
                    }
                    cache.push_back((id, texture));
                }
            },
        );
        cover
    }

    pub(super) fn book_grid<'a>(
        self: &Rc<Self>,
        body: &gtk::Box,
        s: &Source,
        books: impl Iterator<Item = &'a Book>,
        rank: bool,
    ) -> Vec<&'a Book> {
        let shelf = books::flow(6, 12);
        let layout = self.library.borrow().state.profile.cards;
        if layout == 2 {
            shelf.set_min_children_per_line(1);
            shelf.set_max_children_per_line(1);
        } else {
            shelf.set_min_children_per_line(2);
        }
        let collection = self.snapshot();
        let books: Vec<_> = books.filter(|b| b.key == s.key).collect();
        let indices = revenera_core::source_visible(
            books.iter().map(|b| b.candidate()).collect(),
            self.library.borrow().state.profile.blocked_words(),
        );
        let mut visible = Vec::with_capacity(indices.len());
        for index in indices {
            let i = index as usize;
            let book = books[i];
            visible.push(book);
            let (seen, starred) = {
                let library = self.library.borrow();
                let state = &library.state;
                (
                    state.profile.marks && state.online.resume(&book.work()).is_some(),
                    state.profile.favorite_marks
                        && collection
                            .as_ref()
                            .is_some_and(|c| c.find(&book.work()).is_some()),
                )
            };
            let card = gtk::Box::new(if layout == 2 { Horizontal } else { Vertical }, 6);
            card.set_valign(gtk::Align::Start);
            card.append(&self.online_cover(&book.key, &book.cover));
            let metadata = gtk::Box::new(Vertical, 6);
            metadata.set_valign(gtk::Align::Center);
            metadata.set_hexpand(true);
            card.append(&metadata);
            let line = gtk::Box::new(Horizontal, 6);
            if rank {
                line.append(&label(&format!("{:02}", i + 1), "accent"));
            }
            let text = label(&book.title, "heading");
            text.set_max_width_chars(if layout == 2 {
                24
            } else if seen && starred {
                5
            } else {
                8
            });
            line.append(&text);
            if seen {
                let mark = gtk::Image::from_icon_name("object-select-symbolic");
                name(&mark, tr("已阅读"));
                line.append(&mark);
            }
            if starred {
                let mark = gtk::Image::from_icon_name("starred-symbolic");
                name(&mark, tr("已加入收藏"));
                line.append(&mark);
            }
            metadata.append(&line);
            if layout != 1 && !book.subtitle.is_empty() {
                let caption = label(&book.subtitle, "caption");
                caption.set_max_width_chars(12);
                caption.add_css_class("dim-label");
                metadata.append(&caption);
            }
            if !book.details {
                pad(&card, 6);
                shelf.append(&card);
                continue;
            }
            let button = gtk::Button::builder()
                .css_classes(["flat", "book"])
                .child(&card)
                .tooltip_text(&book.title)
                .build();
            name(
                &button,
                &tr_format!(
                    "打开 {}，{}",
                    "打開 {}，{}",
                    "Open {}, {}",
                    book.title,
                    s.name
                ),
            );
            let work = book.work();
            let focus = format!("online:{}:{}", work.identity(), rank);
            self.buttons
                .borrow_mut()
                .insert(focus.clone(), button.clone());
            let weak = Rc::downgrade(self);
            button.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.navigate(Page::Online(work.clone()), Some(focus.clone()));
                }
            });
            books::append_card(&shelf, &button);
        }
        if shelf.first_child().is_none() {
            body.append(&label(tr("没有可显示的漫画，请检查屏蔽词。"), "dim-label"));
        }
        body.append(&shelf);
        visible
    }

    pub(in crate::ui) fn online_detail(self: &Rc<Self>, body: &gtk::Box, work: &Work) {
        let Some(state) = self.source_state(body) else {
            return;
        };
        let Some(source) = state.items.iter().find(|s| s.enabled && s.key == work.key) else {
            group(body, "").add(&self.action(
                tr("管理漫画源"),
                tr("此漫画源已停用或移除。"),
                "preferences-system-symbolic",
                |ui| ui.select(Section::Sources),
            ));
            return;
        };
        let work = work.clone();
        self.with_info(body, source, "", move |ui, slot, s, info| {
            if !info.details {
                slot.append(&label(message("unsupported"), "dim-label"));
                return;
            }
            let detail = ui.view_state().borrow().detail.clone();
            if let Some(data) = detail.filter(|d| d.book.work() == work) {
                ui.show_detail(slot, s, info, &data);
                return;
            }
            let source = s.clone();
            let info = info.clone();
            let slot = slot.clone();
            let loading = label(tr("正在打开漫画…"), "dim-label");
            slot.append(&loading);
            ui.request(
                s.scoped(json!({"op":"detail","id":work.id})),
                move |ui, result: Result<Detail, String>| {
                    slot.remove(&loading);
                    match result {
                        Ok(detail) if detail.book.work() == work => {
                            let detail = Rc::new(detail);
                            ui.view_state().borrow_mut().detail = Some(detail.clone());
                            ui.show_detail(&slot, &source, &info, &detail);
                        }
                        Ok(_) => ui.browse_error(&group(&slot, ""), &source, "wrong_source"),
                        Err(code) => ui.browse_error(&group(&slot, ""), &source, &code),
                    }
                },
            );
        });
    }

    fn show_detail(self: &Rc<Self>, body: &gtk::Box, s: &Source, info: &Info, d: &Detail) {
        let header = gtk::Box::new(Horizontal, 18);
        let book = &d.book;
        let cover = self.online_cover(&book.key, &book.cover);
        cover.set_valign(gtk::Align::Start);
        header.append(&cover);
        let meta = gtk::Box::new(Vertical, 6);
        meta.set_valign(gtk::Align::Center);
        meta.set_hexpand(true);
        meta.append(&label(&s.name, "dim-label"));
        meta.append(&paragraph(&book.title, "title-1"));
        if !d.author.is_empty() {
            meta.append(&paragraph(&d.author, "heading"));
        }
        if !book.subtitle.is_empty() && book.subtitle != d.author {
            meta.append(&paragraph(&book.subtitle, "dim-label"));
        }
        if !d.rating.is_empty() {
            meta.append(&label(
                &tr_format!("评分 {}", "評分 {}", "Rating {}", d.rating),
                "caption",
            ));
        }
        header.append(&meta);
        body.append(&header);
        if !d.description.is_empty() {
            body.append(&paragraph(&d.description, ""));
        }
        if info.search || d.tag_target {
            self.tags(
                body,
                s,
                &d.book.tags,
                &d.book.tag_labels,
                search::TagAction::Details(d),
            );
        } else if !d.book.tags.is_empty() {
            let labels: Vec<_> = browse::display_tags(&d.book.tags, &d.book.tag_labels, Some(d))
                .into_iter()
                .map(|tag| tag.label)
                .collect();
            body.append(&paragraph(&labels.join(" · "), "dim-label"));
        }
        self.detail_tools(body, d, info.read, info.remote || d.remote);
        if info.read && !d.chapters.is_empty() {
            self.chapters(body, d);
        }
        if !d.thumbnails.is_empty() {
            let previews = books::flow(6, 12);
            previews.set_min_children_per_line(2);
            for url in &d.thumbnails {
                previews.append(&self.online_cover(&book.key, url));
            }
            body.append(&label(tr("预览"), "heading"));
            body.append(&previews);
        }
        if self.library.borrow().state.profile.comments && !d.comments.is_empty() {
            let mut comments = None;
            for comment in &d.comments {
                if self.library.borrow().state.profile.comment_blocked(comment) {
                    continue;
                }
                let line = paragraph(comment, "");
                pad(&line, 12);
                comments
                    .get_or_insert_with(|| group(body, tr("评论")))
                    .add(&line);
            }
        }
        if !d.related.is_empty() {
            body.append(&label(tr("相关推荐"), "heading"));
            self.book_grid(body, s, d.related.iter(), false);
        }
    }

    fn chapters(self: &Rc<Self>, body: &gtk::Box, d: &Detail) {
        let work = d.book.work();
        let library = self.library.borrow();
        let marks = library.state.online.marks(&work);
        let target = browse::Chapter::target(&d.chapters, &marks, true, None);
        let saved = browse::Chapter::saved(&d.chapters, &marks, true);
        let last = usize::try_from(target.index)
            .ok()
            .filter(|_| !marks.is_empty());
        let reading = Reading {
            offline: false,
            work,
            book: Arc::new(d.book.clone()),
            chapters: Arc::from(d.chapters.clone()),
            chapter: last.unwrap_or(0),
            page: target.page as u32,
        };
        if target.kind != revenera_core::ReaderTargetKind::Missing {
            let text = if last.is_some() {
                tr("继续阅读")
            } else {
                tr("开始阅读")
            };
            let start = gtk::Button::builder()
                .label(text)
                .css_classes(["pill", "suggested-action"])
                .halign(gtk::Align::Center)
                .build();
            let resume = reading.clone();
            let weak = Rc::downgrade(self);
            start.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.navigate(Page::OnlineRead(resume.clone()), Some("resume".into()));
                }
            });
            self.buttons
                .borrow_mut()
                .insert("resume".into(), start.clone());
            body.append(&start);
        }
        if !marks.is_empty() {
            let text = last.map_or_else(
                || tr("上次阅读的章节已不存在，请重新选择。").into(),
                |i| {
                    format!(
                        "{} · {}",
                        d.chapters[i].label(),
                        books::page_caption(reading.page, saved[i].map_or(0, |p| p.total))
                    )
                },
            );
            let location = label(&text, "dim-label");
            location.set_halign(gtk::Align::Center);
            body.append(&location);
        }
        let single = d.chapters.len() == 1 && d.chapters[0].id.is_empty();
        if single && marks.is_empty() {
            return;
        }
        let list = group(body, tr("章节"));
        let mut order: Vec<_> = d.chapters.iter().enumerate().collect();
        if order.len() > 1 {
            let flipped = self.view_state().borrow().reverse;
            let reverse = flipped ^ self.library.borrow().state.profile.reverse_chapters;
            if reverse {
                order.reverse();
            }
            let sort = icon_button(
                if reverse {
                    "view-sort-ascending-symbolic"
                } else {
                    "view-sort-descending-symbolic"
                },
                if reverse {
                    tr("章节正序")
                } else {
                    tr("章节倒序")
                },
            );
            let weak = Rc::downgrade(self);
            sort.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.view_state().borrow_mut().reverse = !flipped;
                    ui.view_state().borrow_mut().chapter_batch = 0;
                    let offset = ui.scroll.borrow().as_ref().map_or(0., |a| a.value());
                    ui.refresh();
                    ui.restore_focus(None, offset);
                }
            });
            list.set_header_suffix(Some(&sort));
        }
        // Do not allocate thousands of native preference rows for a long series.
        // Indices always refer to the original source order, even in reverse.
        const BATCH: usize = 48;
        let batch = self
            .view_state()
            .borrow()
            .chapter_batch
            .min((order.len() - 1) / BATCH);
        if order.len() > BATCH {
            let sections = (0..order.len().div_ceil(BATCH))
                .map(|i| Choice {
                    id: i.to_string(),
                    title: format!("{}–{}", i * BATCH + 1, ((i + 1) * BATCH).min(order.len())),
                })
                .collect();
            list.add(&self.picker(
                tr("章节范围"),
                &batch.to_string(),
                sections,
                |ui, id| {
                    if let Ok(i) = id.parse() {
                        ui.view_state().borrow_mut().chapter_batch = i;
                        let offset = ui.scroll.borrow().as_ref().map_or(0., |a| a.value());
                        ui.refresh();
                        ui.restore_focus(None, offset);
                    }
                },
            ));
        }
        for (i, chapter) in order.into_iter().skip(batch * BATCH).take(BATCH) {
            let mut target = reading.clone();
            target.chapter = i;
            // "Read from beginning" is an explicit restart. A normal
            // chapter selection resumes that chapter even after a re-sort.
            let point = saved[i].filter(|_| !single);
            target.page = point.map_or(0, |p| p.page);
            let show_mark = point.filter(|_| library.state.profile.marks);
            let subtitle = match show_mark {
                Some(p) => [chapter.group.clone(), books::page_caption(p.page, p.total)]
                    .into_iter()
                    .filter(|text| !text.is_empty())
                    .collect::<Vec<_>>()
                    .join(" · "),
                None => chapter.group.clone(),
            };
            let mut restart = target.clone();
            restart.page = 0;
            let item = self.action(
                if single {
                    tr("从头阅读")
                } else {
                    &chapter.title
                },
                &subtitle,
                if show_mark.is_some() {
                    "object-select-symbolic"
                } else {
                    "text-x-generic-symbolic"
                },
                move |ui| {
                    ui.navigate(Page::OnlineRead(target.clone()), None);
                },
            );
            if last == Some(i) {
                item.add_suffix(&gtk::Image::from_icon_name("bookmark-new-symbolic"));
            }
            if point.is_some_and(|p| p.page > 0) {
                let first = icon_button("media-skip-backward-symbolic", tr("从头阅读"));
                first.set_valign(gtk::Align::Center);
                first.add_css_class("flat");
                let weak = Rc::downgrade(self);
                first.connect_clicked(move |_| {
                    if let Some(ui) = weak.upgrade() {
                        ui.navigate(Page::OnlineRead(restart.clone()), None);
                    }
                });
                item.add_suffix(&first);
            }
            list.add(&item);
        }
    }
}

fn paragraph(text: &str, style: &str) -> gtk::Label {
    let line = label(text, style);
    line.set_wrap(true);
    line.set_wrap_mode(gtk::pango::WrapMode::WordChar);
    line.set_ellipsize(gtk::pango::EllipsizeMode::None);
    line.set_selectable(true);
    line
}
