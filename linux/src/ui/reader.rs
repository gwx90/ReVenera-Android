use super::*;
use crate::pdf;

impl Ui {
    pub(super) fn reader(self: &Rc<Self>, book: &str, page: u32) {
        let canvas = gtk::DrawingArea::builder()
            .hexpand(true)
            .vexpand(true)
            .focusable(true)
            .build();
        let scroll = gtk::ScrolledWindow::builder()
            .hexpand(true)
            .vexpand(true)
            .child(&canvas)
            .hscrollbar_policy(gtk::PolicyType::Automatic)
            .vscrollbar_policy(gtk::PolicyType::Automatic)
            .css_classes(["reader"])
            .build();
        let bar = gtk::Box::new(Horizontal, 6);
        bar.add_css_class("controls");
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
        bar.append(&zoom);
        bar.append(&fit);
        for (id, button) in [
            ("previous", &previous),
            ("next", &next),
            ("zoom", &zoom),
            ("fit", &fit),
        ] {
            button.set_sensitive(false);
            self.buttons.borrow_mut().insert(id.into(), button.clone());
        }
        self.view.append(&scroll);
        self.view.append(&bar);
        let id = book.to_string();
        let path = self.library.borrow().path(book);
        let generation = self.generation.get();
        let weak = Rc::downgrade(self);
        glib::spawn_future_local(async move {
            let result = gio::spawn_blocking(move || pdf::render(&path, page, 2048)).await;
            let Some(ui) = weak
                .upgrade()
                .filter(|ui| !ui.closed.get() && generation == ui.generation.get())
            else {
                return;
            };
            let Ok(Ok(raster)) = result else {
                scroll.set_visible(false);
                bar.set_visible(false);
                let retry = gtk::Button::builder()
                    .label("重试")
                    .halign(gtk::Align::Center)
                    .build();
                retry.connect_clicked(glib::clone!(
                    #[weak]
                    ui,
                    move |_| ui.refresh()
                ));
                let status = adw::StatusPage::builder()
                    .title("无法读取此页")
                    .description("请检查副本是否存在、可读且未损坏。可返回书库或重新选择文件。")
                    .icon_name("dialog-warning-symbolic")
                    .child(&retry)
                    .vexpand(true)
                    .build();
                ui.view.append(&status);
                ui.warn("无法打开漫画", true);
                return;
            };
            let current = raster.page;
            let total = raster.total;
            let Ok(surface) = raster.surface() else {
                ui.warn("无法显示页面", true);
                return;
            };
            let (width, height) = (f64::from(surface.width()), f64::from(surface.height()));
            canvas.set_draw_func(move |_, cr, w, h| {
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
            canvas.queue_draw();
            name(
                &canvas,
                &format!(
                    "{}，第 {} 页，共 {total} 页",
                    library::title(&id),
                    current + 1
                ),
            );
            indicator.set_text(&format!("{} / {}", current + 1, total));
            previous.set_sensitive(current > 0);
            next.set_sensitive(current + 1 < total);
            zoom.set_sensitive(true);
            previous.connect_clicked(glib::clone!(
                #[weak]
                ui,
                #[strong]
                id,
                move |_| ui.turn(&id, current.saturating_sub(1))
            ));
            next.connect_clicked(glib::clone!(
                #[weak]
                ui,
                #[strong]
                id,
                move |_| ui.turn(&id, (current + 1).min(total - 1))
            ));
            zoom.connect_clicked(glib::clone!(
                #[weak]
                canvas,
                #[weak]
                scroll,
                #[weak]
                fit,
                move |button| {
                    let scale = (f64::from(scroll.width()) / width)
                        .min(f64::from(scroll.height()) / height)
                        * 2.;
                    canvas.set_content_width((width * scale).round() as i32);
                    canvas.set_content_height((height * scale).round() as i32);
                    button.set_sensitive(false);
                    fit.set_sensitive(true);
                    fit.grab_focus();
                }
            ));
            fit.connect_clicked(glib::clone!(
                #[weak]
                canvas,
                #[weak]
                zoom,
                move |button| {
                    canvas.set_content_width(0);
                    canvas.set_content_height(0);
                    button.set_sensitive(false);
                    zoom.set_sensitive(true);
                    zoom.grab_focus();
                }
            ));
            let mut lib = ui.library.borrow_mut();
            if !lib.read_only {
                if let Err(msg) = lib.record(&id, current, total) {
                    ui.warn(msg, false);
                }
            }
            canvas.grab_focus();
        });
    }

    fn turn(self: &Rc<Self>, book: &str, page: u32) {
        self.nav.borrow_mut().page = Page::Reading(book.into(), page);
        self.refresh();
    }
}
