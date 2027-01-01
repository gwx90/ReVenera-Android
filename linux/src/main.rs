mod browse;
mod collection;
mod comic;
#[macro_use]
mod i18n;
mod library;
mod modules;
mod navigation;
mod pdf;
mod preferences;
mod sources;
mod ui;

use adw::prelude::*;
use gtk::{gio, glib};
use std::{
    cell::RefCell,
    rc::{Rc, Weak},
};

const ID: &str = "io.github.gwx90.ReVenera";

fn main() -> glib::ExitCode {
    glib::set_application_name("ReVenera");
    let app = adw::Application::builder().application_id(ID).build();
    // A D-Bus notification action can arrive before the first activate.
    // Register it before running GApplication, while keeping Ui window-owned.
    let current = Rc::new(RefCell::new(Weak::<ui::Ui>::new()));
    let action = gio::SimpleAction::new("open-update", Some(glib::VariantTy::STRING));
    action.connect_activate(glib::clone!(
        #[weak]
        app,
        #[strong]
        current,
        move |_, value| {
            let Some(id) = value.and_then(|v| v.str()) else {
                return;
            };
            let cold = app.active_window().is_none();
            if cold {
                app.activate();
            }
            if let Some(ui) = current.borrow().upgrade() {
                ui.receive_update(id, cold);
            }
        }
    ));
    app.add_action(&action);
    app.connect_activate(move |app| {
        if let Some(window) = app.active_window() {
            window.present();
            return;
        }
        gtk::Window::set_default_icon_name(ID);
        let display = gtk::gdk::Display::default().expect("graphical display");
        let css = gtk::CssProvider::new();
        css.load_from_string(include_str!("style.css"));
        gtk::style_context_add_provider_for_display(
            &display,
            &css,
            gtk::STYLE_PROVIDER_PRIORITY_APPLICATION,
        );
        match library::Library::open(glib::user_data_dir().join(ID)) {
            Ok(library) => {
                let ui = ui::Ui::new(app, library);
                current.replace(Rc::downgrade(&ui));
                ui.present();
                // Window callbacks use weak references. Keep one owner for the application lifetime.
                app.connect_shutdown(move |_| {
                    ui.shutdown();
                });
            }
            Err(_) => {
                let status = adw::StatusPage::builder()
                    .title("无法打开本地书库")
                    .description("请检查应用数据目录的读写权限。原文件已保留。")
                    .icon_name("dialog-error-symbolic")
                    .build();
                let content = adw::ToolbarView::new();
                content.add_top_bar(&adw::HeaderBar::new());
                content.set_content(Some(&status));
                adw::ApplicationWindow::builder()
                    .application(app)
                    .title("ReVenera")
                    .content(&content)
                    .default_width(520)
                    .default_height(400)
                    .build()
                    .present();
            }
        }
    });
    app.run()
}
