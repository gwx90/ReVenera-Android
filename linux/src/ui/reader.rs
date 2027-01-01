use super::*;
use crate::pdf;
use std::{rc::Weak, time::Duration};

const HIDE_AFTER: Duration = Duration::from_millis(2500);

pub(super) struct Reader {
    ui: Weak<Ui>,
    book: String,
    pub toolbar: adw::ToolbarView,
    canvas: gtk::DrawingArea,
    scroll: gtk::ScrolledWindow,
    notice: adw::Banner,
    previous: gtk::Button,
    next: gtk::Button,
    indicator: gtk::Label,
    zoom: gtk::Button,
    fit: gtk::Button,
    fullscreen: gtk::Button,
    size: Cell<(f64, f64)>,
    page: Cell<u32>,
    ready: Cell<bool>,
    auto_hide: bool,
    hovering: Cell<bool>,
    timer: RefCell<Option<glib::SourceId>>,
}

impl Drop for Reader {
    fn drop(&mut self) {
        self.cancel_timer();
    }
}

impl Reader {
    pub fn new(ui: &Rc<Ui>, book: &str) -> Rc<Self> {
        let auto_hide = ui.library.borrow().state.auto_hide;
        let toolbar = adw::ToolbarView::new();
        toolbar.set_extend_content_to_top_edge(auto_hide);
        toolbar.set_extend_content_to_bottom_edge(auto_hide);
        let header = adw::HeaderBar::new();
        header.set_title_widget(Some(&adw::WindowTitle::new(library::title(book), "")));
        let back = icon_button("go-previous-symbolic", "返回");
        back.set_action_name(Some("win.back"));
        let fullscreen = icon_button("view-fullscreen-symbolic", "全屏");
        fullscreen.set_action_name(Some("win.fullscreen"));
        fullscreen.set_tooltip_text(Some("全屏 (F11)"));
        header.pack_start(&back);
        header.pack_end(&fullscreen);
        // A native toolbar gives the compositor its usual window controls.
        let top = gtk::Box::new(Vertical, 0);
        top.add_css_class("background");
        top.append(&header);
        let notice = adw::Banner::new("");
        notice.set_use_markup(false);
        notice.connect_button_clicked(glib::clone!(
            #[weak]
            ui,
            move |_| ui.pick()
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
        let previous = icon_button("go-previous-symbolic", "上一页");
        let next = icon_button("go-next-symbolic", "下一页");
        let zoom = icon_button("zoom-in-symbolic", "放大");
        let fit = icon_button("zoom-fit-best-symbolic", "适应窗口");
        let indicator = label("正在打开…", "book-status");
        indicator.set_xalign(0.5);
        indicator.set_width_chars(9);
        bar.append(&previous);
        bar.append(&indicator);
        bar.append(&next);
        bar.append(&gtk::Separator::new(Vertical));
        bar.append(&zoom);
        bar.append(&fit);
        let bottom = gtk::Box::new(Vertical, 0);
        bottom.set_css_classes(&["toolbar", "background"]);
        bottom.append(&bar);
        toolbar.add_bottom_bar(&bottom);
        let reader = Rc::new(Self {
            ui: Rc::downgrade(ui),
            book: book.into(),
            toolbar,
            canvas,
            scroll,
            previous,
            next,
            indicator,
            zoom,
            fit,
            fullscreen,
            notice,
            auto_hide,
            timer: RefCell::default(),
            size: Cell::default(),
            hovering: Cell::new(false),
            ready: Cell::new(false),
            page: Cell::new(0),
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
        reader
    }

    fn connect(self: &Rc<Self>) {
        for (button, step) in [(&self.previous, -1), (&self.next, 1)] {
            button.connect_clicked(glib::clone!(
                #[weak(rename_to=reader)]
                self,
                move |_| reader.load(reader.page.get().saturating_add_signed(step))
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
            move |_, _, _, _| reader.toggle_tools()
        ));
        self.canvas.add_controller(tap);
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
            ("view-restore-symbolic", "退出全屏")
        } else {
            ("view-fullscreen-symbolic", "全屏")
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
        let button = match key {
            Key::Tab | Key::ISO_Left_Tab => {
                self.show_tools();
                return false;
            }
            Key::space if self.canvas.has_focus() => {
                self.toggle_tools();
                return true;
            }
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
        let (width, height) = self.size.get();
        let scale = if zoomed {
            (f64::from(self.scroll.width()) / width).min(f64::from(self.scroll.height()) / height)
                * 2.
        } else {
            0.
        };
        self.canvas
            .set_content_width((width * scale).round() as i32);
        self.canvas
            .set_content_height((height * scale).round() as i32);
        self.fit.set_sensitive(zoomed);
        self.zoom.set_sensitive(!zoomed);
        self.canvas.grab_focus();
        self.schedule_hide();
    }

    pub fn warn(&self, message: &str, retry: bool) {
        self.cancel_timer();
        self.reveal(true);
        self.notice.set_title(message);
        self.notice.set_button_label(retry.then_some("重新选择"));
        self.notice.set_revealed(true);
    }

    pub fn load(self: &Rc<Self>, page: u32) {
        let Some(ui) = self.ui.upgrade() else { return };
        self.cancel_timer();
        self.ready.set(false);
        for b in [&self.previous, &self.next, &self.zoom, &self.fit] {
            b.set_sensitive(false);
        }
        let path = ui.library.borrow().path(&self.book);
        let weak = Rc::downgrade(self);
        glib::spawn_future_local(async move {
            let result = gio::spawn_blocking(move || pdf::render(&path, page, 2048)).await;
            // No stale worker may update progress after leaving this reader.
            let Some(reader) = weak.upgrade() else { return };
            let Some(ui) = reader.ui.upgrade().filter(|ui| !ui.closed.get()) else {
                return;
            };
            let Ok(Ok(raster)) = result else {
                reader.failed(page);
                return;
            };
            let current = raster.page;
            let total = raster.total;
            let Ok(surface) = raster.surface() else {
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
            reader
                .size
                .set((f64::from(surface.width()), f64::from(surface.height())));
            let (width, height) = reader.size.get();
            reader.canvas.set_draw_func(move |_, cr, w, h| {
                let scale = (f64::from(w) / width).min(f64::from(h) / height);
                cr.translate(
                    (f64::from(w) - width * scale) * 0.5,
                    (f64::from(h) - height * scale) * 0.5,
                );
                cr.scale(scale, scale);
                if cr.set_source_surface(&surface, 0., 0.).is_ok() {
                    let _ = cr.paint();
                }
            });
            reader.canvas.queue_draw();
            let id = &reader.book;
            name(
                &reader.canvas,
                &format!(
                    "{}，第 {} 页，共 {total} 页",
                    library::title(id),
                    current + 1
                ),
            );
            reader
                .indicator
                .set_text(&format!("{} / {}", current + 1, total));
            reader.page.set(current);
            reader.previous.set_sensitive(current > 0);
            reader.next.set_sensitive(current + 1 < total);
            reader.ready.set(true);
            reader.set_zoom(false);
            ui.nav.borrow_mut().page = Page::Reading(id.clone(), current);
            let mut lib = ui.library.borrow_mut();
            if lib.read_only {
                reader.warn("书库记录暂时只读，无法保存进度。", false);
            } else if let Err(msg) = lib.record(id, current, total) {
                reader.warn(msg, false);
            }
        });
    }

    fn failed(self: &Rc<Self>, page: u32) {
        self.indicator.set_text("无法读取");
        let retry = gtk::Button::builder()
            .label("重试")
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
            .title("无法读取此页")
            .description("请检查副本是否存在、可读且未损坏。可返回书库或重新选择文件。")
            .icon_name("dialog-warning-symbolic")
            .child(&retry)
            .build();
        self.toolbar.set_extend_content_to_top_edge(false);
        self.toolbar.set_extend_content_to_bottom_edge(false);
        self.toolbar.set_content(Some(&status));
        self.warn("无法打开漫画", true);
        retry.grab_focus();
    }
}
