use super::*;
use crate::{
    browse::Reading,
    comic::{Chapter, Index},
    library::{Mode, Position},
};
use std::{rc::Weak, sync::Arc, time::Duration};

const HIDE_AFTER: Duration = Duration::from_millis(2500);

pub(super) struct Reader {
    ui: Weak<Ui>,
    book: String,
    key: String,
    remote: Option<RefCell<Reading>>,
    refs: RefCell<Arc<Vec<String>>>,
    pub toolbar: adw::ToolbarView,
    canvas: gtk::DrawingArea,
    scroll: gtk::ScrolledWindow,
    notice: adw::Banner,
    navigation: gtk::Box,
    previous: gtk::Button,
    next: gtk::Button,
    indicator: gtk::Label,
    zoom: gtk::Button,
    fit: gtk::Button,
    fullscreen: gtk::Button,
    bookmark: gtk::Button,
    title: adw::WindowTitle,
    controls: gtk::Button,
    index: RefCell<Option<Arc<Index>>>,
    retry_key: RefCell<Option<String>>,
    missing: Cell<Option<u32>>,
    mode: Cell<Mode>,
    total: Cell<u32>,
    zoom_level: Cell<f64>,
    arranging: Cell<bool>,
    images: RefCell<Vec<pages::Sheet>>,
    tiles: RefCell<Vec<pages::Tile>>,
    page: Cell<u32>,
    spread: Cell<Option<revenera_core::ReaderSpread>>,
    ready: Cell<bool>,
    opened: Cell<bool>,
    visit: glib::GString,
    auto_hide: bool,
    limit_width: bool,
    long_zoom: bool,
    hovering: Cell<bool>,
    timer: RefCell<Option<glib::SourceId>>,
}

impl Drop for Reader {
    fn drop(&mut self) {
        self.cancel_timer();
    }
}

impl Reader {
    pub fn new(ui: &Rc<Ui>, book: &str, remote: Option<Reading>) -> Rc<Self> {
        let auto_hide = ui.library.borrow().state.auto_hide;
        let toolbar = adw::ToolbarView::new();
        toolbar.set_extend_content_to_top_edge(auto_hide);
        toolbar.set_extend_content_to_bottom_edge(auto_hide);
        let header = adw::HeaderBar::new();
        let lib = ui.library.borrow();
        let title = adw::WindowTitle::new(
            if remote.is_some() {
                book
            } else {
                lib.display_name(book)
            },
            "",
        );
        drop(lib);
        header.set_title_widget(Some(&title));
        let back = icon_button("go-previous-symbolic", tr("返回"));
        back.set_action_name(Some("win.back"));
        let fullscreen = icon_button("view-fullscreen-symbolic", tr("全屏"));
        fullscreen.set_action_name(Some("win.fullscreen"));
        fullscreen.set_tooltip_text(Some(tr("全屏 (F11)")));
        header.pack_start(&back);
        header.pack_end(&fullscreen);
        let bookmark = icon_button("bookmark-new-symbolic", tr("收藏当前页"));
        bookmark.set_tooltip_text(Some(tr("收藏当前页 (Ctrl+Shift+D)")));
        header.pack_end(&bookmark);
        // A native toolbar gives the compositor its usual window controls.
        let top = gtk::Box::new(Vertical, 0);
        top.add_css_class("background");
        top.append(&header);
        let notice = adw::Banner::new("");
        notice.set_use_markup(false);
        notice.connect_button_clicked(glib::clone!(
            #[weak]
            ui,
            move |_| ui.retry_pick()
        ));
        top.append(&notice);
        toolbar.add_top_bar(&top);
        let canvas = gtk::DrawingArea::builder()
            .hexpand(true)
            .vexpand(true)
            .focusable(true)
            .build();
        let scroll = gtk::ScrolledWindow::builder()
            .hexpand(true)
            .vexpand(true)
            .child(&canvas)
            .css_classes(["reader"])
            .build();
        toolbar.set_content(Some(&scroll));
        let bar = gtk::Box::new(Horizontal, 6);
        bar.set_halign(gtk::Align::Center);
        let previous = icon_button("go-previous-symbolic", tr("上一页"));
        let next = icon_button("go-next-symbolic", tr("下一页"));
        let zoom = icon_button("zoom-in-symbolic", tr("放大"));
        let fit = icon_button("zoom-fit-best-symbolic", tr("适应窗口"));
        let indicator = label(tr("正在打开…"), "book-status");
        indicator.set_xalign(0.5);
        indicator.set_width_chars(9);
        let navigation = gtk::Box::new(Horizontal, 0);
        navigation.append(&previous);
        let jump = gtk::Box::new(Horizontal, 4);
        jump.append(&indicator);
        jump.append(&gtk::Image::from_icon_name("pan-down-symbolic"));
        let controls = gtk::Button::builder()
            .child(&jump)
            .tooltip_text(tr("章节与阅读方式 (G)"))
            .css_classes(["flat"])
            .build();
        name(&controls, tr("章节与阅读方式"));
        navigation.append(&controls);
        navigation.append(&next);
        bar.append(&navigation);
        bar.append(&gtk::Separator::new(Vertical));
        bar.append(&zoom);
        bar.append(&fit);
        let bottom = gtk::Box::new(Vertical, 0);
        bottom.set_css_classes(&["toolbar", "background"]);
        bottom.append(&bar);
        toolbar.add_bottom_bar(&bottom);
        let key = remote
            .as_ref()
            .map_or_else(|| book.to_owned(), |r| r.work.identity());
        let prefs = &ui.library.borrow().state;
        let reader = Rc::new(Self {
            ui: Rc::downgrade(ui),
            book: book.into(),
            remote: remote.map(RefCell::new),
            refs: RefCell::default(),
            toolbar,
            canvas,
            scroll,
            navigation,
            previous,
            next,
            indicator,
            zoom,
            fit,
            fullscreen,
            bookmark,
            notice,
            auto_hide,
            limit_width: prefs.profile.limit_width,
            long_zoom: prefs.profile.long_zoom,
            timer: RefCell::default(),
            title,
            controls,
            mode: Cell::new(prefs.profile.reader(&key, prefs.mode)),
            key,
            index: RefCell::default(),
            retry_key: RefCell::default(),
            missing: Cell::default(),
            total: Cell::default(),
            zoom_level: Cell::new(1.),
            arranging: Cell::default(),
            images: RefCell::default(),
            tiles: RefCell::default(),
            hovering: Cell::new(false),
            ready: Cell::new(false),
            opened: Cell::new(false),
            visit: glib::uuid_string_random(),
            page: Cell::new(0),
            spread: Cell::new(None),
        });
        for panel in [top, bottom] {
            let hover = gtk::EventControllerMotion::new();
            hover.connect_enter(glib::clone!(
                #[weak]
                reader,
                move |_, _, _| {
                    reader.hovering.set(true);
                    reader.cancel_timer();
                }
            ));
            hover.connect_leave(glib::clone!(
                #[weak]
                reader,
                move |_| {
                    reader.hovering.set(false);
                    reader.schedule_hide();
                }
            ));
            panel.add_controller(hover);
        }
        reader.connect();
        let seconds = prefs.profile.auto_seconds;
        if seconds > 0 {
            let weak = Rc::downgrade(&reader);
            glib::timeout_add_local(Duration::from_secs(seconds.into()), move || {
                let Some(reader) = weak.upgrade() else {
                    return glib::ControlFlow::Break;
                };
                let Some(ui) = reader.ui.upgrade() else {
                    return glib::ControlFlow::Break;
                };
                if ui.window.is_active()
                    && !ui.privacy.hidden()
                    && ui.window.visible_dialog().is_none()
                    && reader.ready.get()
                    && reader.canvas.has_focus()
                    && reader.next.is_sensitive()
                    && !reader.hovering.get()
                    && reader.zoom_level.get() == 1.
                {
                    if let Some(next) = reader
                        .spread
                        .get()
                        .and_then(|s| u32::try_from(s.auto_next).ok())
                    {
                        reader.open_page(next, 0.);
                    }
                }
                glib::ControlFlow::Continue
            });
        }
        reader
    }

    pub fn save_picture(self: &Rc<Self>) {
        if !self.ready.get() {
            return;
        }
        let Some(ui) = self.ui.upgrade() else { return };
        if let Some(remote) = &self.remote {
            let reading = remote.borrow();
            if let Some(url) = self.refs.borrow().get(reading.page as usize) {
                ui.save_online_picture(&reading, url);
            }
        } else if let Some(index) = self.index.borrow().as_ref() {
            let mark = library::LocalPicture {
                id: self.book.clone(),
                position: index.position(self.page.get(), self.total.get()),
            };
            let result = ui.library.borrow_mut().save(|s| {
                s.pictures.retain(|p| !p.matches(&mark));
                s.pictures.insert(0, mark);
            });
            ui.toast(result.err().unwrap_or(tr("已加入图片收藏")));
        }
    }

    fn connect(self: &Rc<Self>) {
        self.bookmark.connect_clicked(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |_| reader.save_picture()
        ));
        self.controls.connect_clicked(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |_| reader.options()
        ));
        for adjustment in [self.scroll.vadjustment(), self.scroll.hadjustment()] {
            adjustment.connect_page_size_notify(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                move |_| {
                    let weak = Rc::downgrade(&reader);
                    glib::idle_add_local_once(move || {
                        if let Some(reader) = weak.upgrade().filter(|r| r.ready.get()) {
                            reader.arrange(0.);
                        }
                    });
                }
            ));
            adjustment.connect_value_changed(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                move |_| reader.scrolled()
            ));
        }
        self.canvas.set_draw_func(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |_, cr, _, _| {
                for tile in reader.tiles.borrow().iter() {
                    let _ = tile.paint(cr);
                }
            }
        ));
        for (button, step) in [(&self.previous, -1), (&self.next, 1)] {
            button.connect_clicked(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                move |_| {
                    let Some(spread) = reader.spread.get() else {
                        return;
                    };
                    let next = if step > 0 {
                        spread.next
                    } else {
                        spread.previous
                    };
                    if let Ok(target) = u32::try_from(next) {
                        reader.open_page(target, 0.);
                    } else if reader.remote.is_some() {
                        reader.change_chapter(step > 0);
                    }
                }
            ));
        }
        for (button, zoomed) in [(&self.zoom, true), (&self.fit, false)] {
            button.connect_clicked(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                move |_| reader.set_zoom(zoomed)
            ));
        }
        // KWin can send motion notifications while the bars animate under a
        // stationary pointer. Compare positions in the fixed window coordinates.
        let motion = gtk::EventControllerMotion::new();
        motion.set_propagation_phase(gtk::PropagationPhase::Capture);
        let last = Cell::new(None);
        motion.connect_motion(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |_, x, y| {
                if last.replace(Some((x, y))) != Some((x, y)) {
                    reader.show_tools();
                }
            }
        ));
        self.toolbar.add_controller(motion);
        let tap = gtk::GestureClick::new();
        tap.set_button(gdk::BUTTON_PRIMARY);
        tap.connect_released(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |_, count, x, _| {
                let Some(ui) = reader.ui.upgrade() else {
                    return;
                };
                let (tap, reverse, zoom, bookmark) = {
                    let library = ui.library.borrow();
                    let prefs = &library.state.profile;
                    (
                        prefs.tap,
                        prefs.reverse_tap,
                        prefs.double_zoom,
                        prefs.bookmark_double,
                    )
                };
                let side = x / f64::from(reader.canvas.width().max(1));
                if tap && !(0.3..=0.7).contains(&side) {
                    let button = if (side > 0.7) ^ reader.mode.get().rtl() ^ reverse {
                        &reader.next
                    } else {
                        &reader.previous
                    };
                    if count == 1 && reader.ready.get() && button.is_sensitive() {
                        button.emit_clicked();
                    }
                } else if count == 2 && bookmark {
                    reader.save_picture();
                } else if count == 2 && zoom && reader.ready.get() {
                    reader.set_zoom(reader.zoom_level.get() == 1.);
                } else if count == 1 {
                    reader.toggle_tools();
                }
            }
        ));
        self.canvas.add_controller(tap);
        if self.long_zoom {
            let hold = gtk::GestureLongPress::new();
            let active = Rc::new(Cell::new(false));
            hold.connect_pressed(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                #[strong]
                active,
                move |gesture, _, _| {
                    if reader.ready.get() && reader.zoom_level.get() == 1. {
                        gesture.set_state(gtk::EventSequenceState::Claimed);
                        active.set(true);
                        reader.set_zoom(true);
                    }
                }
            ));
            hold.connect_end(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                move |_, _| {
                    if active.replace(false) {
                        reader.set_zoom(false);
                    }
                }
            ));
            self.canvas.add_controller(hold);
        }
        self.canvas.connect_has_focus_notify(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |canvas| {
                if canvas.has_focus() {
                    reader.schedule_hide();
                }
            }
        ));
    }

    fn cancel_timer(&self) {
        if let Some(timer) = self.timer.take() {
            timer.remove();
        }
    }

    fn schedule_hide(self: &Rc<Self>) {
        self.cancel_timer();
        if !self.auto_hide || !self.ready.get() || self.hovering.get() || self.notice.is_revealed()
        {
            return;
        }
        let weak = Rc::downgrade(self);
        self.timer
            .replace(Some(glib::timeout_add_local_once(HIDE_AFTER, move || {
                if let Some(reader) = weak.upgrade() {
                    reader.timer.take();
                    if reader.canvas.has_focus() && !reader.hovering.get() {
                        reader.reveal(false);
                    }
                }
            })));
    }

    fn reveal(&self, visible: bool) {
        self.toolbar.set_reveal_top_bars(visible);
        self.toolbar.set_reveal_bottom_bars(visible);
        self.canvas
            .set_cursor_from_name((!visible).then_some("none"));
    }

    fn show_tools(self: &Rc<Self>) {
        self.reveal(true);
        self.schedule_hide();
    }

    fn toggle_tools(self: &Rc<Self>) {
        self.canvas.grab_focus();
        if self.auto_hide
            && self.ready.get()
            && self.toolbar.reveals_top_bars()
            && !self.notice.is_revealed()
        {
            self.cancel_timer();
            self.reveal(false);
        } else {
            self.show_tools();
        }
    }

    pub fn fullscreen_changed(self: &Rc<Self>, active: bool) {
        let (icon, title) = if active {
            ("view-restore-symbolic", tr("退出全屏"))
        } else {
            ("view-fullscreen-symbolic", tr("全屏"))
        };
        self.fullscreen.set_icon_name(icon);
        self.fullscreen
            .set_tooltip_text(Some(&format!("{title} (F11)")));
        name(&self.fullscreen, title);
        if self.ready.get() {
            self.canvas.grab_focus();
        }
        self.show_tools();
    }

    pub fn key(self: &Rc<Self>, key: gdk::Key) -> bool {
        use gdk::Key;
        let mode = self.mode.get();
        if mode.continuous() && self.ready.get() && self.canvas.has_focus() {
            let axis = match key {
                Key::Up | Key::Down if mode == Mode::Vertical => Some(self.scroll.vadjustment()),
                Key::Left | Key::Right if mode != Mode::Vertical => Some(self.scroll.hadjustment()),
                _ => None,
            };
            if let Some(axis) = axis {
                let step = if matches!(key, Key::Up | Key::Left) {
                    -0.75
                } else {
                    0.75
                };
                axis.set_value(axis.value() + step * axis.page_size());
                return true;
            }
        }
        let button = match key {
            Key::Tab | Key::ISO_Left_Tab => {
                self.show_tools();
                return false;
            }
            Key::space if self.canvas.has_focus() => {
                self.toggle_tools();
                return true;
            }
            Key::g | Key::G => &self.controls,
            Key::bracketleft | Key::bracketright if self.ready.get() => {
                self.change_chapter(key == Key::bracketright);
                return true;
            }
            Key::Left if self.mode.get().rtl() => &self.next,
            Key::Right if self.mode.get().rtl() => &self.previous,
            Key::Up if self.mode.get() == Mode::PagedVertical => &self.previous,
            Key::Down if self.mode.get() == Mode::PagedVertical => &self.next,
            Key::Left | Key::Page_Up => &self.previous,
            Key::Right | Key::Page_Down => &self.next,
            Key::plus | Key::equal => &self.zoom,
            Key::minus | Key::_0 => &self.fit,
            _ => return false,
        };
        if button.is_sensitive() {
            button.emit_clicked();
        }
        true
    }

    fn set_zoom(self: &Rc<Self>, zoomed: bool) {
        self.zoom_level.set(if zoomed { 2. } else { 1. });
        self.arrange(0.);
        self.fit.set_sensitive(zoomed);
        self.zoom.set_sensitive(!zoomed);
        self.canvas.grab_focus();
        self.schedule_hide();
    }

    pub fn warn(&self, message: &str, retry: bool) {
        self.cancel_timer();
        self.reveal(true);
        self.notice.set_title(message);
        self.notice
            .set_button_label(retry.then_some(tr("重新选择")));
        self.notice.set_revealed(true);
    }

    pub fn load(self: &Rc<Self>, page: u32) {
        self.open_page(page, 0.);
    }

    fn open_page(self: &Rc<Self>, page: u32, offset: f64) {
        let Some(ui) = self.ui.upgrade() else { return };
        self.cancel_timer();
        self.ready.set(false);
        self.bookmark.set_sensitive(false);
        for b in [
            &self.previous,
            &self.next,
            &self.zoom,
            &self.fit,
            &self.controls,
        ] {
            b.set_sensitive(false);
        }
        if let Some(remote) = &self.remote {
            let reading = remote.borrow().clone();
            let urls = self.refs.borrow().clone();
            let mode = self.mode.get();
            self.indicator.set_text(tr("正在打开…"));
            let weak = Rc::downgrade(self);
            ui.browse_job(
                false,
                move |shelf| pages::Batch::online(&shelf, &reading, page, mode, urls),
                move |ui, result| {
                    let Some(reader) = weak.upgrade() else { return };
                    match result {
                        Ok((batch, urls)) => {
                            reader.refs.replace(urls);
                            reader.display(ui, batch, page, offset);
                        }
                        Err(code) => reader.remote_failed(ui, page, &code),
                    }
                },
            );
            return;
        }
        let lib = ui.library.borrow();
        let path = lib.path(&self.book);
        let index = self.index.borrow().clone();
        let key = self
            .retry_key
            .borrow()
            .clone()
            .or_else(|| ui.nav.borrow().browse.borrow().bookmark.clone())
            .or_else(|| lib.state.pages.get(&self.book).map(|p| p.key.clone()))
            .unwrap_or_default();
        let mode = self.mode.get();
        let weak = Rc::downgrade(self);
        glib::spawn_future_local(async move {
            let result =
                gio::spawn_blocking(move || pages::Batch::load(&path, index, page, key, mode))
                    .await;
            let Some(reader) = weak.upgrade() else { return };
            let Some(ui) = reader.ui.upgrade().filter(|ui| !ui.closed.get()) else {
                return;
            };
            let Ok(Ok(batch)) = result else {
                reader.failed(page);
                return;
            };
            reader.display(&ui, batch, page, offset);
        });
    }

    fn display(self: &Rc<Self>, ui: &Rc<Ui>, batch: pages::Batch, page: u32, offset: f64) {
        let reader = self;
        let mode = self.mode.get();
        let (current, total, missing) = (batch.current, batch.total, batch.missing);
        let position = if let Some(remote) = &reader.remote {
            let reading = remote.borrow();
            let ch = &reading.chapters[reading.chapter];
            Position {
                group: ch.group.clone(),
                chapter: ch.title.clone(),
                page: current,
                total,
                ..Position::default()
            }
        } else {
            batch.index.as_ref().unwrap().position(current, total)
        };
        let spread = batch.spread;
        reader.spread.set(Some(spread));
        reader.index.replace(batch.index.clone());
        reader.retry_key.take();
        let Ok(images) = batch.surfaces() else {
            if reader.remote.is_some() {
                reader.remote_failed(ui, page, "image");
                return;
            }
            reader.failed(page);
            return;
        };
        reader
            .toolbar
            .set_extend_content_to_top_edge(reader.auto_hide);
        reader
            .toolbar
            .set_extend_content_to_bottom_edge(reader.auto_hide);
        reader.toolbar.set_content(Some(&reader.scroll));
        reader.notice.set_revealed(false);
        reader.title.set_subtitle(&position.location());
        reader.page.set(current);
        reader.total.set(total);
        reader.images.replace(images);
        reader.arrange(offset);
        let id = &reader.book;
        name(
            &reader.canvas,
            &tr_format!(
                "{}，{}，第 {} 页，共 {total} 页",
                "{}，{}，第 {} 頁，共 {total} 頁",
                "{}, {}, page {} of {total}",
                if reader.remote.is_some() {
                    id.clone()
                } else {
                    ui.library.borrow().display_name(id).to_owned()
                },
                position.location(),
                current + 1
            ),
        );
        let end = current + spread.count as u32;
        let range = if current + 1 == end {
            end.to_string()
        } else {
            format!("{}–{end}", current + 1)
        };
        reader.indicator.set_text(&format!("{range} / {total}"));
        reader
            .indicator
            .set_visible(ui.library.borrow().state.profile.show_number);
        reader.navigation.set_direction(if mode.rtl() {
            gtk::TextDirection::Rtl
        } else {
            gtk::TextDirection::Ltr
        });
        let (back, forward) = if mode.rtl() {
            ("go-next-symbolic", "go-previous-symbolic")
        } else if matches!(mode, Mode::Vertical | Mode::PagedVertical) {
            ("go-up-symbolic", "go-down-symbolic")
        } else {
            ("go-previous-symbolic", "go-next-symbolic")
        };
        reader.previous.set_icon_name(back);
        reader.next.set_icon_name(forward);
        let (prev_ch, next_ch) = reader.remote.as_ref().map_or((false, false), |r| {
            let r = r.borrow();
            (r.adjacent(-1).is_some(), r.adjacent(1).is_some())
        });
        for (button, label, enabled) in [
            (
                &reader.previous,
                if current == 0 && prev_ch {
                    tr("上一章")
                } else {
                    tr("上一页")
                },
                current > 0 || prev_ch,
            ),
            (
                &reader.next,
                if end >= total && next_ch {
                    tr("下一章")
                } else {
                    tr("下一页")
                },
                end < total || next_ch,
            ),
        ] {
            button.set_sensitive(enabled);
            button.set_tooltip_text(Some(label));
            name(button, label);
        }
        reader.controls.set_sensitive(true);
        reader.fit.set_sensitive(reader.zoom_level.get() > 1.);
        reader.zoom.set_sensitive(reader.zoom_level.get() == 1.);
        reader.canvas.grab_focus();
        reader.ready.set(true);
        reader.bookmark.set_sensitive(true);
        reader.schedule_hide();
        if let Some(remote) = &reader.remote {
            let mut reading = remote.borrow_mut();
            reading.page = current;
            if !reader.opened.replace(true) {
                ui.collection_read(&reading.work.key, &reading.work.id, &reader.visit);
            }
            ui.nav.borrow_mut().page = Page::OnlineRead(reading.clone());
            if let Err(msg) = ui.library.borrow_mut().record_online(&reading, total) {
                reader.warn(msg, false);
            }
            return;
        }
        ui.nav.borrow_mut().page = Page::Reading(id.clone(), current);
        let mut lib = ui.library.borrow_mut();
        if missing || reader.missing.get() == Some(current) {
            reader.missing.set(Some(current));
            reader.warn(
                tr("原阅读页已缺失，暂时显示附近页面。翻页后保存新进度。"),
                false,
            );
        } else if lib.read_only {
            reader.warn(tr("书库记录暂时只读，无法保存进度。"), false);
        } else if let Err(msg) = lib.record(id, position, !reader.opened.get()) {
            reader.warn(msg, false);
        } else {
            reader.missing.set(None);
            drop(lib);
            ui.nav.borrow().browse.borrow_mut().bookmark = None;
            if !reader.opened.replace(true) {
                ui.collection_read(crate::collection::LOCAL, id, &reader.visit);
            }
        }
    }

    fn remote_failed(self: &Rc<Self>, ui: &Rc<Ui>, page: u32, code: &str) {
        let mut target = self.remote.as_ref().unwrap().borrow().clone();
        target.page = page;
        let state = ui.sources.state();
        let source = state.as_ref().and_then(|state| {
            state
                .items
                .iter()
                .find(|s| s.key == target.work.key && s.enabled)
        });
        let actions = adw::PreferencesGroup::new();
        if target.offline {
            ui.refresh_downloads();
            let downloads = gtk::Button::builder()
                .label(tr("查看下载"))
                .action_name("win.downloads")
                .build();
            actions.add(&downloads);
        } else if let Some(s) = source {
            ui.browse_error(&actions, s, code);
        }
        ui.nav.borrow_mut().page = Page::OnlineRead(target);
        self.indicator.set_text(tr("无法读取"));
        let status = adw::StatusPage::builder()
            .title(tr("无法读取此页"))
            .description(sources::message(code))
            .icon_name("dialog-warning-symbolic")
            .child(&actions)
            .build();
        self.toolbar.set_extend_content_to_top_edge(false);
        self.toolbar.set_extend_content_to_bottom_edge(false);
        self.toolbar.set_content(Some(&status));
        self.reveal(true);
    }

    fn arrange(&self, offset: f64) {
        let x = self.scroll.hadjustment();
        let y = self.scroll.vadjustment();
        if x.page_size() <= 0. || y.page_size() <= 0. || self.arranging.replace(true) {
            return;
        }
        let mode = self.mode.get();
        let (width, height, tiles) = pages::arrange(
            &self.images.borrow(),
            mode,
            self.zoom_level.get(),
            x.page_size(),
            y.page_size(),
            self.limit_width,
        );
        let start = tiles
            .iter()
            .find(|tile| tile.page == self.page.get())
            .map_or(0., |t| t.start);
        self.tiles.replace(tiles);
        self.canvas.set_content_width(width.ceil() as i32);
        self.canvas.set_content_height(height.ceil() as i32);
        x.set_upper(width.ceil());
        y.set_upper(height.ceil());
        if mode == Mode::Vertical {
            x.set_value(0.);
            y.set_value(start + offset);
        } else if mode.continuous() {
            x.set_value(start + offset);
            y.set_value(0.);
        } else {
            x.set_value((width - x.page_size()) / 2.);
            y.set_value(0.);
        }
        self.canvas.queue_draw();
        self.arranging.set(false);
    }

    fn scrolled(self: &Rc<Self>) {
        let mode = self.mode.get();
        if !mode.continuous() || !self.ready.get() || self.arranging.get() {
            return;
        }
        let axis = if mode == Mode::Vertical {
            self.scroll.vadjustment()
        } else {
            self.scroll.hadjustment()
        };
        let center = axis.value() + axis.page_size() * 0.5;
        let tiles = self.tiles.borrow();
        if let Some(tile) = tiles.iter().find(|t| t.start <= center && center < t.end) {
            if tile.page != self.page.get() {
                self.open_page(tile.page, axis.value() - tile.start);
            }
        }
    }

    fn go_to(self: &Rc<Self>, chapter: usize, page: u32) {
        if let Some(remote) = &self.remote {
            let mut reading = remote.borrow_mut();
            if chapter >= reading.chapters.len() {
                return;
            }
            if reading.chapter != chapter {
                reading.chapter = chapter;
                self.refs.take();
            }
        }
        self.load(page);
    }

    fn change_chapter(self: &Rc<Self>, forward: bool) {
        if let Some(remote) = &self.remote {
            let next = remote.borrow().adjacent(if forward { 1 } else { -1 });
            if let Some(i) = next {
                self.go_to(i, if forward { 0 } else { pages::LAST_PAGE });
            }
            return;
        }
        let Some(index) = self.index.borrow().clone() else {
            return;
        };
        let chapters = index.chapters(self.total.get());
        let current = chapters.partition_point(|ch| ch.end <= self.page.get());
        if let Some(ch) = chapters.get(current.saturating_add_signed(if forward { 1 } else { -1 }))
        {
            self.load(ch.start);
        }
    }

    fn options(self: &Rc<Self>) {
        let Some(ui) = self.ui.upgrade() else { return };
        self.show_tools();
        let (chapters, current, saved_pages) = if let Some(remote) = &self.remote {
            let reading = remote.borrow();
            let library = ui.library.borrow();
            let marks = library.state.online.marks(&reading.work);
            let saved = crate::browse::Chapter::saved(&reading.chapters, &marks, !reading.offline);
            let list: Vec<Chapter> = reading
                .chapters
                .iter()
                .enumerate()
                .map(|(i, ch)| Chapter {
                    label: ch.label(),
                    start: 0,
                    end: if i == reading.chapter {
                        self.total.get()
                    } else {
                        saved[i].map_or(1, |p| p.total.max(p.page + 1))
                    },
                })
                .collect();
            let pages: Vec<_> = saved
                .iter()
                .map(|mark| mark.map_or(0, |p| p.page))
                .collect();
            (list, reading.chapter, pages)
        } else if let Some(index) = self.index.borrow().as_ref() {
            let list = index.chapters(self.total.get());
            let selected = list.partition_point(|ch| ch.end <= self.page.get());
            (list, selected, vec![])
        } else {
            return;
        };
        let chapters = Rc::new(chapters);
        let chapter = &chapters[current];
        let titles = gtk::StringList::new(&[]);
        for ch in chapters.iter() {
            titles.append(&ch.label);
        }
        let picker = adw::ComboRow::builder()
            .title(tr("章节"))
            .model(&titles)
            .selected(current as u32)
            .build();
        let number = adw::SpinRow::with_range(1., f64::from(chapter.end - chapter.start), 1.);
        number.set_title(tr("章内页码"));
        number.set_value(f64::from(self.page.get() - chapter.start + 1));
        picker.connect_selected_notify(glib::clone!(
            #[strong]
            chapters,
            #[weak]
            number,
            move |picker| {
                if let Some(ch) = chapters.get(picker.selected() as usize) {
                    number.set_range(1., f64::from(ch.end - ch.start));
                    number.set_value(f64::from(
                        saved_pages
                            .get(picker.selected() as usize)
                            .copied()
                            .unwrap_or(0)
                            + 1,
                    ));
                }
            }
        ));
        let mode = self.mode.get().picker();
        let previous = {
            let lib = ui.library.borrow();
            let profile = &lib.state.profile;
            if profile.overrides.contains_key(&self.key) {
                2
            } else if profile.device_mode.is_some() {
                1
            } else {
                0
            }
        };
        let scope = adw::ComboRow::builder()
            .title(tr("阅读方式适用范围"))
            .model(&gtk::StringList::new(&[
                tr("全局"),
                tr("仅此设备"),
                tr("仅此漫画"),
                tr("此漫画恢复继承"),
            ]))
            .selected(previous)
            .build();
        scope.connect_selected_notify(glib::clone!(
            #[weak]
            mode,
            move |row| mode.set_sensitive(row.selected() != 3)
        ));
        let list = gtk::ListBox::new();
        list.add_css_class("boxed-list");
        list.set_selection_mode(gtk::SelectionMode::None);
        list.append(&picker);
        list.append(&number);
        list.append(&mode);
        list.append(&scope);
        let dialog = adw::AlertDialog::builder()
            .heading(tr("章节与阅读方式"))
            .extra_child(&list)
            .close_response("cancel")
            .default_response("apply")
            .build();
        dialog.add_response("cancel", tr("取消"));
        dialog.add_response("apply", tr("应用"));
        dialog.set_response_appearance("apply", adw::ResponseAppearance::Suggested);
        let weak = Rc::downgrade(self);
        glib::spawn_future_local(async move {
            if dialog.choose_future(Some(&ui.window)).await != "apply" {
                return;
            }
            let Some(reader) = weak.upgrade() else { return };
            let Some(chapter) = chapters.get(picker.selected() as usize) else {
                return;
            };
            let Some(&selected) = Mode::ALL.get(mode.selected() as usize) else {
                return;
            };
            if reader.mode.get() != selected || scope.selected() != previous {
                let saved = ui.library.borrow_mut().save(|s| {
                    let p = &mut s.profile;
                    match scope.selected() {
                        0 => {
                            s.mode = selected;
                            p.device_mode = None;
                            p.overrides.remove(&reader.key);
                        }
                        1 => {
                            p.device_mode = Some(selected);
                            p.overrides.remove(&reader.key);
                        }
                        2 => {
                            p.overrides.insert(reader.key.clone(), selected);
                        }
                        _ => {
                            p.overrides.remove(&reader.key);
                        }
                    }
                });
                if let Err(msg) = saved {
                    ui.toast(msg);
                    return;
                }
                let s = &ui.library.borrow().state;
                reader.mode.set(s.profile.reader(&reader.key, s.mode));
            }
            reader.go_to(
                picker.selected() as usize,
                chapter.start + number.value() as u32 - 1,
            );
        });
    }

    fn failed(self: &Rc<Self>, page: u32) {
        // A replacement or repaired archive may have a different order.
        if let Some(index) = self.index.take() {
            self.retry_key
                .replace(Some(index.position(page, self.total.get()).key));
        }
        self.indicator.set_text(tr("无法读取"));
        let retry = gtk::Button::builder()
            .label(tr("重试"))
            .halign(gtk::Align::Center)
            .build();
        retry.connect_clicked(glib::clone!(
            #[weak(rename_to=reader)]
            self,
            move |button| {
                button.set_sensitive(false);
                reader.load(page);
            }
        ));
        let status = adw::StatusPage::builder()
            .title(tr("无法读取此页"))
            .description(tr(
                "请检查副本是否存在、可读且未损坏。可返回书库或重新选择文件。",
            ))
            .icon_name("dialog-warning-symbolic")
            .child(&retry)
            .build();
        self.toolbar.set_extend_content_to_top_edge(false);
        self.toolbar.set_extend_content_to_bottom_edge(false);
        self.toolbar.set_content(Some(&status));
        self.warn(tr("无法打开漫画"), true);
        retry.grab_focus();
    }
}
