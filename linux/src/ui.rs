mod books;
mod cover;
mod management;
mod pages;
mod privacy;
mod reader;
mod settings;
mod sources;

use crate::i18n::tr;
use crate::{
    library::{self, Library},
    navigation::{Navigation, Page, Section, MENU},
};
use adw::prelude::*;
use gtk::{
    gdk, gio, glib,
    Orientation::{Horizontal, Vertical},
};
use std::{
    cell::{Cell, RefCell},
    collections::HashMap,
    rc::Rc,
};

pub struct Ui {
    window: adw::ApplicationWindow,
    privacy: privacy::Privacy,
    committing: Cell<bool>,
    split: adw::OverlaySplitView,
    stage: gtk::Stack,
    reader: RefCell<Option<Rc<reader::Reader>>>,
    sidebar: gtk::ListBox,
    title: adw::WindowTitle,
    back: gtk::Button,
    search: gtk::SearchEntry,
    view: gtk::Box,
    notice: adw::Banner,
    overlay: adw::ToastOverlay,
    library: RefCell<Library>,
    sources: sources::Sources,
    nav: RefCell<Navigation>,
    buttons: RefCell<HashMap<String, gtk::Button>>,
    scroll: RefCell<Option<gtk::Adjustment>>,
    menu: glib::WeakRef<gtk::PopoverMenu>,
    generation: Cell<u64>,
    daily_batch: RefCell<Option<books::DailyBatch>>,
    editing_search: Cell<bool>,
    importing: Cell<bool>,
    folder_picker: Cell<bool>,
    closed: Cell<bool>,
}

fn name(widget: &impl IsA<gtk::Accessible>, label: &str) {
    widget.update_property(&[gtk::accessible::Property::Label(label)]);
}
fn icon_button(icon: &str, hint: &str) -> gtk::Button {
    let b = gtk::Button::from_icon_name(icon);
    b.set_tooltip_text(Some(hint));
    name(&b, hint);
    b
}
fn label(text: &str, style: &str) -> gtk::Label {
    let l = gtk::Label::new(Some(text));
    l.set_xalign(0.);
    l.set_ellipsize(gtk::pango::EllipsizeMode::End);
    if !style.is_empty() {
        l.add_css_class(style);
    }
    l
}
fn pad(w: &impl IsA<gtk::Widget>, n: i32) {
    w.set_margin_start(n);
    w.set_margin_end(n);
    w.set_margin_top(n);
    w.set_margin_bottom(n);
}

impl Ui {
    pub fn new(app: &adw::Application, library: Library) -> Rc<Self> {
        crate::i18n::select(library.state.profile.language);
        let (w, h) = library.state.size;
        let window = adw::ApplicationWindow::builder()
            .application(app)
            .title("ReVenera")
            .default_width(w.clamp(360, 2400))
            .default_height(h.clamp(420, 1600))
            .width_request(320)
            .height_request(360)
            .build();
        let split = adw::OverlaySplitView::builder()
            .min_sidebar_width(200.)
            .max_sidebar_width(248.)
            .sidebar_width_fraction(0.23)
            .build();
        let breakpoint = adw::Breakpoint::new(adw::BreakpointCondition::new_length(
            adw::BreakpointConditionLengthType::MaxWidth,
            760.,
            adw::LengthUnit::Sp,
        ));
        breakpoint.add_setter(&split, "collapsed", Some(&true.to_value()));
        window.add_breakpoint(breakpoint);
        let sidebar = gtk::ListBox::new();
        sidebar.add_css_class("navigation-sidebar");
        name(&sidebar, tr("主导航"));
        for &(_, title, icon) in MENU {
            let title = tr(title);
            let content = gtk::Box::new(Horizontal, 12);
            content.append(&gtk::Image::from_icon_name(icon));
            content.append(&gtk::Label::new(Some(title)));
            let row = gtk::ListBoxRow::new();
            row.set_child(Some(&content));
            name(&row, title);
            sidebar.append(&row);
        }
        sidebar.set_header_func(|row, _| {
            let i = row.index();
            if i == 4 || i == 9 {
                let heading = label(if i == 4 { tr("书库") } else { tr("管理") }, "heading");
                heading.add_css_class("dim-label");
                heading.add_css_class("section");
                row.set_header(Some(&heading));
            }
        });
        let left = adw::ToolbarView::new();
        let header = adw::HeaderBar::new();
        let brand = gtk::Box::new(Horizontal, 8);
        let icon = gdk::Texture::from_bytes(&glib::Bytes::from_static(include_bytes!(
            "../../docs/images/logo.png"
        )))
        .expect("bundled ReVenera icon");
        let avatar = adw::Avatar::new(26, Some("ReVenera"), false);
        avatar.set_custom_image(Some(&icon));
        brand.append(&avatar);
        brand.append(&adw::WindowTitle::new("ReVenera", ""));
        header.set_title_widget(Some(&brand));
        left.add_top_bar(&header);
        left.set_content(Some(
            &gtk::ScrolledWindow::builder()
                .hscrollbar_policy(gtk::PolicyType::Never)
                .child(&sidebar)
                .build(),
        ));
        split.set_sidebar(Some(&left));

        let content = adw::ToolbarView::new();
        let bar = adw::HeaderBar::new();
        let toggle = gtk::ToggleButton::builder()
            .icon_name("sidebar-show-symbolic")
            .tooltip_text(tr("切换侧栏 (F9)"))
            .build();
        name(&toggle, tr("切换侧栏"));
        split
            .bind_property("show-sidebar", &toggle, "active")
            .bidirectional()
            .sync_create()
            .build();
        let back = icon_button("go-previous-symbolic", tr("返回"));
        back.set_action_name(Some("win.back"));
        let title = adw::WindowTitle::new(tr("首页"), "");
        bar.set_title_widget(Some(&title));
        bar.pack_start(&toggle);
        bar.pack_start(&back);
        let open = icon_button("document-open-symbolic", tr("导入漫画"));
        open.set_action_name(Some("win.open"));
        let find = icon_button("system-search-symbolic", tr("搜索"));
        find.set_action_name(Some("win.find"));
        let folder = icon_button("folder-new-symbolic", tr("导入图片文件夹"));
        folder.set_action_name(Some("win.open-folder"));
        bar.pack_end(&open);
        bar.pack_end(&folder);
        bar.pack_end(&find);
        content.add_top_bar(&bar);
        let search = gtk::SearchEntry::builder()
            .placeholder_text(tr("搜索漫画或来源"))
            .visible(false)
            .build();
        name(&search, tr("搜索漫画或来源"));
        pad(&search, 12);
        search.set_margin_top(0);
        content.add_top_bar(&search);
        let notice = adw::Banner::new("");
        notice.set_use_markup(false);
        content.add_top_bar(&notice);
        let overlay = adw::ToastOverlay::new();
        let view = gtk::Box::new(Vertical, 0);
        content.set_content(Some(&view));
        split.set_content(Some(&content));
        let stage = gtk::Stack::builder()
            .hhomogeneous(false)
            .vhomogeneous(false)
            .transition_type(gtk::StackTransitionType::Crossfade)
            .transition_duration(180)
            .build();
        stage.add_child(&split);
        overlay.set_child(Some(&stage));
        let privacy = privacy::Privacy::new(&window, &overlay);
        let nav = Navigation::new(library.state.profile.start_page(library.state.section));
        let ui = Rc::new(Self {
            privacy,
            committing: Cell::new(false),
            window,
            split,
            stage,
            reader: RefCell::default(),
            sidebar,
            title,
            back,
            search,
            view,
            notice,
            overlay,
            library: RefCell::new(library),
            sources: sources::Sources::default(),
            nav: RefCell::new(nav),
            buttons: RefCell::default(),
            scroll: RefCell::default(),
            menu: glib::WeakRef::new(),
            generation: Cell::new(0),
            daily_batch: RefCell::default(),
            editing_search: Cell::new(false),
            importing: Cell::new(false),
            folder_picker: Cell::new(false),
            closed: Cell::new(false),
        });
        ui.connect(app);
        ui
    }

    pub fn present(self: &Rc<Self>) {
        self.apply_appearance();
        self.start_privacy();
        self.window.present();
    }

    pub fn shutdown(&self) {
        if self.closed.replace(true) {
            return;
        }
        self.sources.cancel();
        let section = self.nav.borrow().section;
        let size = self.window.default_size();
        let mut lib = self.library.borrow_mut();
        if !lib.read_only {
            if let Err(e) = lib.save(|s| {
                s.section = if section == Section::Settings {
                    Section::Home
                } else {
                    section
                };
                if size.0 > 0 && size.1 > 0 {
                    s.size = size;
                }
            }) {
                eprintln!("{e}");
            }
        }
    }

    fn connect(self: &Rc<Self>, app: &adw::Application) {
        let bind = |id: &str, keys: &[&str], callback: fn(&Rc<Self>)| {
            let action = gio::SimpleAction::new(id, None);
            let weak = Rc::downgrade(self);
            action.connect_activate(move |a, _| {
                if let Some(ui) = weak.upgrade() {
                    if ui.committing.get() || (ui.privacy.hidden() && a.name() != "quit") {
                        return;
                    }
                    callback(&ui)
                }
            });
            self.window.add_action(&action);
            app.set_accels_for_action(&format!("win.{id}"), keys);
        };
        bind("lock", &["<Control>l"], |ui| {
            if ui.privacy.enabled() {
                ui.cover_window();
            } else {
                ui.toast(tr("请先在设置中启用应用锁。"));
            }
        });
        bind("open", &["<Control>o"], Self::pick);
        bind("open-folder", &["<Control><Shift>o"], Self::pick_folder);
        bind("downloads", &["<Control>j"], |ui| {
            ui.select(Section::Downloads)
        });
        bind("picture", &["<Control><Shift>d"], |ui| {
            if let Some(reader) = ui.reader.borrow().clone() {
                reader.save_picture();
            }
        });
        bind("find", &["<Control>f"], Self::find);
        bind("back", &["<Alt>Left"], Self::back);
        bind("sidebar", &["F9"], |ui| {
            if ui.reader.borrow().is_none() {
                ui.split.set_show_sidebar(!ui.split.shows_sidebar())
            }
        });
        bind("fullscreen", &["F11"], |ui| {
            if ui.reader.borrow().is_some() {
                if ui.window.is_fullscreen() {
                    ui.window.unfullscreen();
                } else {
                    ui.window.fullscreen();
                }
            }
        });
        self.window.connect_fullscreened_notify(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |window| {
                if let Some(reader) = ui.reader.borrow().as_ref() {
                    reader.fullscreen_changed(window.is_fullscreen());
                };
            }
        ));
        bind("settings", &["<Control>comma"], |ui| {
            ui.select(Section::Settings)
        });
        bind("quit", &["<Control>q"], |ui| ui.window.close());
        bind("favorite", &["<Control>d"], |ui| {
            let page = ui.nav.borrow().page.clone();
            if let Page::Details(book) | Page::Reading(book, _) = page {
                ui.favorite(&book);
            } else if let Page::Online(work) = page {
                ui.favorite_detail(&work);
            }
        });
        self.window.connect_close_request(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            #[upgrade_or]
            glib::Propagation::Proceed,
            move |_| {
                if ui.committing.get() {
                    return glib::Propagation::Stop;
                }
                ui.shutdown();
                glib::Propagation::Proceed
            }
        ));
        self.split.connect_show_sidebar_notify(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |split| {
                if split.shows_sidebar() {
                    // The split view can restore focus to an old row when it
                    // expands, implicitly changing GtkListBox's selection.
                    let weak = Rc::downgrade(&ui);
                    split.add_tick_callback(move |_, _| {
                        if let Some(ui) = weak.upgrade() {
                            glib::idle_add_local_once(move || {
                                if ui.split.shows_sidebar() {
                                    ui.sync_sidebar();
                                }
                            });
                        }
                        glib::ControlFlow::Break
                    });
                }
            }
        ));
        self.sidebar.connect_row_activated(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_, row| {
                ui.select(MENU[row.index() as usize].0);
            }
        ));
        self.notice.connect_button_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |_| ui.retry_pick()
        ));
        self.search.connect_changed(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |entry| {
                if ui.editing_search.get() {
                    return;
                }
                {
                    let mut nav = ui.nav.borrow_mut();
                    if let Page::Search(text) = &mut nav.page {
                        *text = entry.text().to_string();
                        nav.batch = 0;
                    }
                }
                ui.reset_query();
                ui.refresh();
            }
        ));
        self.search.connect_activate(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            move |entry| {
                if ui.submit_search() {
                    return;
                }
                let first = ui.nav.borrow().batch * books::BATCH;
                let book = ui
                    .library
                    .borrow()
                    .search(&entry.text())
                    .into_iter()
                    .nth(first);
                if let Some(book) = book {
                    ui.details(&book);
                }
            }
        ));
        let keys = gtk::EventControllerKey::new();
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        keys.connect_key_pressed(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            #[upgrade_or]
            glib::Propagation::Proceed,
            move |_, key, _, mods| ui.key(key, mods).into()
        ));
        self.window.add_controller(keys);
    }

    fn key(self: &Rc<Self>, key: gdk::Key, mods: gdk::ModifierType) -> bool {
        use gdk::Key;
        if self.privacy.hidden() || self.committing.get() {
            return false;
        }
        if self.window.visible_dialog().is_some() {
            // Modal controls own Escape, arrows and Enter.
            return false;
        }
        if let Some(menu) = self.menu.upgrade() {
            if key == Key::Escape {
                menu.popdown();
                return true;
            }
            return false;
        }
        if key == Key::Escape {
            if self.reader.borrow().is_some() && self.window.is_fullscreen() {
                self.window.unfullscreen();
                return true;
            }
            self.back();
            return true;
        }
        if mods.contains(gdk::ModifierType::CONTROL_MASK) {
            let tab = match key {
                Key::_1 => Section::Home,
                Key::_2 => Section::Favorites,
                Key::_3 => Section::Explore,
                Key::_4 => Section::Categories,
                Key::_5 => Section::Updates,
                _ => return false,
            };
            self.select(tab);
            return true;
        }
        if mods.contains(gdk::ModifierType::ALT_MASK) {
            return false;
        }
        let reader = self.reader.borrow().clone();
        reader.is_some_and(|reader| reader.key(key))
    }

    fn sync_sidebar(&self) {
        let nav = self.nav.borrow();
        if nav.searching() {
            self.sidebar.unselect_all();
            return;
        }
        let index = MENU.iter().position(|item| item.0 == nav.section).unwrap();
        if let Some(row) = self.sidebar.row_at_index(index as i32) {
            self.sidebar.select_row(Some(&row));
            if self.split.shows_sidebar()
                && (self.split.is_collapsed() || self.sidebar.focus_child().is_some())
            {
                row.grab_focus();
            }
        }
    }

    fn select(self: &Rc<Self>, section: Section) {
        if self.split.is_collapsed() {
            self.split.set_show_sidebar(false);
        }
        self.navigate(Page::List(section), None);
    }
    fn find(self: &Rc<Self>) {
        if self.split.is_collapsed() {
            self.split.set_show_sidebar(false);
        }
        if !matches!(self.nav.borrow().page, Page::Search(_)) {
            self.navigate(Page::Search(String::new()), None);
        }
        self.search.grab_focus();
        self.search.select_region(0, -1);
    }
    fn navigate(self: &Rc<Self>, page: Page, focus: Option<String>) {
        if self.nav.borrow().page == page {
            return;
        }
        let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
        self.nav.borrow_mut().open(page, offset, focus);
        self.refresh();
    }
    fn back(self: &Rc<Self>) {
        if self.split.is_collapsed() && self.split.shows_sidebar() {
            self.split.set_show_sidebar(false);
            return;
        }
        let place = self.nav.borrow_mut().back();
        if let Some(place) = place {
            self.refresh();
            self.restore_focus(place.focus, place.offset);
        }
    }

    fn restore_focus(self: &Rc<Self>, focus: Option<String>, offset: f64) {
        let generation = self.generation.get();
        let weak = Rc::downgrade(self);
        self.view.add_tick_callback(move |_, _| {
            if let Some(ui) = weak
                .upgrade()
                .filter(|ui| ui.generation.get() == generation)
            {
                if let Some(adjustment) = ui.scroll.borrow().as_ref() {
                    adjustment.set_value(offset);
                }
                if let Some(button) = focus
                    .as_ref()
                    .and_then(|key| ui.buttons.borrow().get(key).cloned())
                {
                    button.grab_focus();
                } else if ui.search.is_visible() {
                    ui.search.grab_focus();
                }
            }
            glib::ControlFlow::Break
        });
    }
    fn warn(&self, text: &str, retry: bool) {
        if let Some(reader) = self.reader.borrow().as_ref() {
            reader.warn(text, retry);
            return;
        }
        self.notice.set_title(text);
        self.notice
            .set_button_label(retry.then_some(tr("重新选择")));
        self.notice.set_revealed(true);
    }
    fn toast(&self, msg: &str) {
        self.overlay.add_toast(adw::Toast::new(msg));
    }
    fn refresh(self: &Rc<Self>) {
        if let Some(menu) = self.menu.upgrade() {
            menu.popdown();
        }
        if let Some(reader) = self.reader.take() {
            self.stage.set_visible_child(&self.split);
            self.stage.remove(&reader.toolbar);
            if self.window.is_fullscreen() {
                self.window.unfullscreen();
            }
        }
        self.generation.set(self.generation.get() + 1);
        self.sources.cancel();
        self.view.set_sensitive(true);
        self.buttons.borrow_mut().clear();
        self.scroll.replace(None);
        while let Some(child) = self.view.first_child() {
            self.view.remove(&child);
        }
        self.notice.set_revealed(false);
        if self.library.borrow().read_only {
            self.warn(
                tr("记录无法读取，已保留原文件。收藏、布局和进度暂不能保存。"),
                false,
            );
        }
        let nav = self.nav.borrow();
        self.back.set_visible(!nav.history.is_empty());
        self.sync_sidebar();
        self.editing_search.set(true);
        self.search.set_visible(matches!(nav.page, Page::Search(_)));
        if let Page::Search(text) = &nav.page {
            if self.search.text() != text.as_str() {
                self.search.set_text(text);
            }
        }
        self.editing_search.set(false);
        let lib = self.library.borrow();
        self.title.set_title(match &nav.page {
            Page::List(section) => section.item().1,
            Page::Source(_) => tr("漫画源详情"),
            Page::SourceSettings(_) => tr("源设置"),
            Page::Search(_) => tr("搜索"),
            Page::Online(_) => tr("漫画详情"),
            Page::TagCategory { title, .. } => title,
            Page::OnlineRead(reading) => &reading.book.title,
            Page::Details(book) | Page::Reading(book, _) => lib.display_name(book),
        });
        drop(lib);
        let opening = match &nav.page {
            Page::Reading(book, page) => Some((book, *page, None)),
            Page::OnlineRead(reading) => {
                Some((&reading.book.title, reading.page, Some(reading.clone())))
            }
            _ => None,
        };
        if let Some((book, page, remote)) = opening {
            let reader = reader::Reader::new(self, book, remote);
            self.stage.add_child(&reader.toolbar);
            self.stage.set_visible_child(&reader.toolbar);
            self.reader.replace(Some(reader.clone()));
            reader.load(page);
            return;
        }
        if nav.page == Page::List(Section::Settings) {
            self.settings();
            return;
        }
        let body = gtk::Box::new(Vertical, 18);
        pad(&body, 18);
        let clamp = adw::Clamp::builder()
            .maximum_size(1100)
            .tightening_threshold(840)
            .child(&body)
            .build();
        let scroll = gtk::ScrolledWindow::builder()
            .vexpand(true)
            .hscrollbar_policy(gtk::PolicyType::Never)
            .child(&clamp)
            .build();
        self.scroll.replace(Some(scroll.vadjustment()));
        self.view.append(&scroll);
        match &nav.page {
            Page::Search(term) => self.search_page(&body, term),
            Page::Online(work) => self.online_detail(&body, work),
            Page::TagCategory { key, script, .. } => self.tag_category(&body, key, script),
            Page::Details(book) => self.detail_page(&body, book),
            Page::List(section) => self.list(&body, *section),
            Page::Source(key) => self.source_page(&body, Some(key)),
            Page::SourceSettings(key) => self.source_settings(&body, key),
            Page::Reading(..) | Page::OnlineRead(_) => unreachable!(),
        }
    }

    fn list(self: &Rc<Self>, body: &gtk::Box, section: Section) {
        let lib = self.library.borrow();
        match section {
            Section::Home => self.home(body),
            Section::Favorites | Section::Updates | Section::Pictures | Section::Downloads => {
                self.collection_page(body, section)
            }
            Section::History => {
                if !lib.state.pages.is_empty() || !lib.state.online.progress.is_empty() {
                    self.history_button(body);
                }
                self.books(
                    body,
                    lib.recent(),
                    tr("开始阅读后会在这里留下记录。"),
                    false,
                )
            }
            Section::Explore | Section::Local => {
                if section == Section::Explore {
                    self.discover_sources(body, false);
                    body.append(&label(tr("本地漫画"), "title-2"));
                }
                let downloaded = section == Section::Local && self.downloaded_books(body);
                if !downloaded || !lib.books.is_empty() {
                    self.books(body, lib.books.clone(), tr("书库还是空的"), true);
                }
            }
            Section::Categories => {
                self.discover_sources(body, true);
                body.append(&label(tr("按来源浏览"), "title-2"));
                self.link(body, Section::Local);
            }
            Section::Sources => self.source_page(body, None),
            Section::Settings => unreachable!("preferences own their scroll view"),
        }
    }
}
