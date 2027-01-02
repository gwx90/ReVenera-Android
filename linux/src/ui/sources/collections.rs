//! The shared shelf serializes durable changes. The GTK thread only owns UI
//! snapshots. Long transfers and update checks never block navigation or edits.
mod backup;
mod downloads;
mod exchange;
mod favorites;
mod pictures;
mod remote;
mod updates;

use super::*;
use crate::browse::Chapter;
use crate::collection::{self, Collection, Job, Picture, Remote, Status, DEFAULT, LOCAL};
use std::collections::VecDeque;

type Change = (Value, Box<dyn FnOnce(&Rc<Ui>, &Collection)>);

struct Badge {
    section: Section,
    button: glib::WeakRef<gtk::Button>,
    count: glib::WeakRef<gtk::Label>,
}

#[derive(Default)]
pub(super) struct Desk {
    data: RefCell<Option<Rc<Collection>>>,
    error: Cell<bool>,
    saving: Cell<bool>,
    badges: RefCell<Vec<Badge>>,
    edits: RefCell<VecDeque<Change>>,
    downloading: Cell<bool>,
    halted: Cell<bool>,
    checking: Cell<bool>,
    notification: RefCell<Option<String>>,
    pending_backup: RefCell<Option<backup::Pending>>,
    server_revision: RefCell<Option<backup::Revision>>,
    progress: RefCell<HashMap<String, glib::WeakRef<adw::ActionRow>>>,
}

fn choices(values: &[(&str, &str)]) -> Vec<Choice> {
    values
        .iter()
        .map(|(id, title)| Choice {
            id: (*id).into(),
            title: (*title).into(),
        })
        .collect()
}
fn list() -> gtk::ListBox {
    gtk::ListBox::builder()
        .selection_mode(gtk::SelectionMode::None)
        .css_classes(["boxed-list"])
        .build()
}
fn dialog(title: &str, contents: &impl IsA<gtk::Widget>, accept: &str) -> adw::AlertDialog {
    let d = adw::AlertDialog::builder()
        .heading(title)
        .extra_child(contents)
        .close_response("cancel")
        .default_response("apply")
        .build();
    d.add_response("cancel", tr("取消"));
    d.add_response("apply", accept);
    d.set_response_appearance("apply", adw::ResponseAppearance::Suggested);
    d
}

impl Ui {
    fn desk(&self) -> &Desk {
        &self.sources.collection
    }
    pub(super) fn snapshot(&self) -> Option<Rc<Collection>> {
        self.desk().data.borrow().clone()
    }
    pub(in crate::ui) fn start_collection(self: &Rc<Self>) {
        self.install_update_timer();
        if glib::user_data_dir()
            .join(crate::ID)
            .join("Sources")
            .is_dir()
            || !self.library.borrow().state.favorites.is_empty()
        {
            self.open_shelf();
        }
    }

    pub(super) fn shelf_ready(self: &Rc<Self>) {
        self.desk().edits.borrow_mut().push_front((
            Value::Null,
            Box::new(|ui, _| {
                ui.check_if_enabled();
                let page = ui.nav.borrow().page.clone();
                let has_history = !ui.library.borrow().state.online.progress.is_empty();
                if (matches!(page, Page::List(Section::Home | Section::History)) && has_history)
                    || (page == Page::List(Section::Home)
                        && ui
                            .library
                            .borrow()
                            .state
                            .layout
                            .modules
                            .values()
                            .any(|m| m.online.is_some()))
                {
                    ui.refresh();
                }
            }),
        ));
        self.drain_changes();
    }

    pub(in crate::ui) fn sync_stars(self: &Rc<Self>) {
        self.change_library(Value::Null, |_, _| {});
    }

    pub(in crate::ui) fn forget_local(self: &Rc<Self>, id: &str) {
        self.edit(json!({"op":"unfavorite","key":LOCAL,"id":id}));
    }

    fn change_library(
        self: &Rc<Self>,
        request: Value,
        done: impl FnOnce(&Rc<Self>, &Collection) + 'static,
    ) {
        self.desk()
            .edits
            .borrow_mut()
            .push_back((request, Box::new(done)));
        if self.sources.shelf.borrow().is_some() {
            self.drain_changes();
        } else {
            self.open_shelf();
        }
    }

    // Serialize quick edits so two consecutive reads preserve their order.
    // The page transfer and update workers publish independent revisions.
    fn drain_changes(self: &Rc<Self>) {
        if self.closed.get() || self.desk().saving.get() {
            return;
        }
        let Some(shelf) = self.sources.shelf.borrow().clone() else {
            return;
        };
        let Some((request, done)) = self.desk().edits.borrow_mut().pop_front() else {
            return;
        };
        let stars = if request.is_null() && !self.library.borrow().read_only {
            let lib = self.library.borrow();
            Some(
                lib.books
                    .iter()
                    .map(|id| {
                        (
                            id.clone(),
                            lib.state
                                .favorites
                                .contains(id)
                                .then(|| lib.display_name(id).to_owned()),
                        )
                    })
                    .collect(),
            )
        } else {
            None
        };
        let default_folder = self.library.borrow().state.favorite_folder.clone();
        self.desk().saving.set(true);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let result = gio::spawn_blocking(move || {
                if request.is_null() {
                    collection::reconcile(&shelf, stars, &default_folder)
                } else {
                    perform(&shelf, request)
                }
            })
            .await
            .unwrap_or_else(|_| Err("storage".into()));
            if ui.closed.get() {
                return;
            }
            match result {
                Ok(data) => {
                    let data = Rc::new(data);
                    ui.publish(data.clone());
                    done(&ui, &data);
                    ui.refresh_collection();
                    ui.run_download();
                }
                Err(code) => {
                    if ui.snapshot().is_none() {
                        ui.desk().error.set(true);
                        ui.refresh_collection();
                    }
                    ui.toast(message(&code));
                }
            }
            ui.desk().saving.set(false);
            ui.drain_changes();
        });
    }

    fn publish(&self, data: Rc<Collection>) {
        if self
            .snapshot()
            .is_none_or(|old| old.revision <= data.revision)
        {
            self.desk().data.replace(Some(data));
            self.desk().error.set(false);
            self.update_badges();
        }
    }

    pub(in crate::ui) fn collection_shortcut(
        &self,
        section: Section,
        button: &gtk::Button,
        content: &gtk::Box,
    ) {
        let count = label("", "dim-label");
        count.set_max_width_chars(3);
        content.append(&count);
        self.desk().badges.borrow_mut().push(Badge {
            section,
            button: button.downgrade(),
            count: count.downgrade(),
        });
        self.update_badges();
    }

    // A background check should update the count without rebuilding the
    // home page or interrupting keyboard navigation.
    fn update_badges(&self) {
        let lib = self.library.borrow();
        let data = self.snapshot();
        let folder = &lib.state.follow_folder;
        self.desk().badges.borrow_mut().retain(|badge| {
            let (Some(button), Some(count)) = (badge.button.upgrade(), badge.count.upgrade())
            else {
                return false;
            };
            let (n, unit) = if badge.section == Section::Pictures {
                (
                    lib.state.pictures.len() + data.as_ref().map_or(0, |s| s.pictures.len()),
                    tr("张"),
                )
            } else {
                let n = data.as_ref().map_or(0, |s| {
                    s.favorites
                        .iter()
                        .filter(|e| {
                            e.updated && e.following && (folder.is_empty() || *folder == e.folder)
                        })
                        .map(|e| e.book.work())
                        .collect::<std::collections::HashSet<_>>()
                        .len()
                });
                (n, tr("部未读"))
            };
            count.set_visible(n > 0);
            count.set_label(
                if n > 99 {
                    "99+".to_owned()
                } else {
                    n.to_string()
                }
                .as_str(),
            );
            let title = badge.section.item().1;
            if n > 0 {
                name(&button, &format!("{title}，{n} {unit}"));
            } else {
                name(&button, title);
            }
            true
        });
    }

    fn refresh_collection(self: &Rc<Self>) {
        if matches!(
            self.nav.borrow().page,
            Page::List(
                Section::Local
                    | Section::Favorites
                    | Section::Pictures
                    | Section::Updates
                    | Section::Downloads
            )
        ) {
            let offset = self.scroll.borrow().as_ref().map_or(0., |a| a.value());
            self.refresh();
            self.restore_focus(None, offset);
        }
    }

    fn edit(self: &Rc<Self>, req: Value) {
        self.change_library(req, |_, _| {});
    }

    fn confirm(
        self: &Rc<Self>,
        heading: &str,
        body: &str,
        accept: &str,
        do_it: impl FnOnce(&Rc<Ui>) + 'static,
    ) {
        let d = adw::AlertDialog::builder()
            .heading(heading)
            .body(body)
            .default_response("cancel")
            .close_response("cancel")
            .build();
        d.add_response("cancel", tr("取消"));
        d.add_response("confirm", accept);
        d.set_response_appearance("confirm", adw::ResponseAppearance::Destructive);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await == "confirm" && !ui.closed.get() {
                do_it(&ui);
            }
        });
    }

    fn edit_name(
        self: &Rc<Self>,
        heading: &str,
        current: &str,
        saved: impl FnOnce(&Rc<Ui>, String) + 'static,
    ) {
        let rows = list();
        let input = adw::EntryRow::builder()
            .title(tr("文件夹名称"))
            .text(current)
            .activates_default(true)
            .build();
        rows.append(&input);
        let d = dialog(heading, &rows, tr("保存"));
        d.set_focus(Some(&input));
        input.select_region(0, -1);
        d.set_response_enabled("apply", false);
        input.connect_changed(glib::clone!(
            #[weak]
            d,
            move |e| {
                d.set_response_enabled("apply", library::valid_title(e.text().trim()));
            }
        ));
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await == "apply" && !ui.closed.get() {
                saved(&ui, input.text().trim().into());
            }
        });
    }

    fn tool(
        self: &Rc<Self>,
        icon: &str,
        title: &str,
        pressed: impl Fn(&Rc<Ui>) + 'static,
    ) -> gtk::Button {
        let b = icon_button(icon, title);
        b.add_css_class("flat");
        b.set_valign(gtk::Align::Center);
        let weak = Rc::downgrade(self);
        b.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                pressed(&ui)
            }
        });
        b
    }

    pub(in crate::ui) fn collection_page(self: &Rc<Self>, body: &gtk::Box, section: Section) {
        let Some(sources) = self.source_state(body) else {
            return;
        };
        let Some(state) = self.snapshot() else {
            if self.desk().error.get() {
                group(body, "").add(&self.action(
                    tr("重新读取书库"),
                    message("storage"),
                    "view-refresh-symbolic",
                    |ui| ui.sync_stars(),
                ));
                if section == Section::Favorites {
                    let lib = self.library.borrow();
                    self.books(
                        body,
                        lib.books
                            .iter()
                            .filter(|id| lib.state.favorites.contains(*id))
                            .cloned()
                            .collect(),
                        tr("还没有本地收藏"),
                        false,
                    );
                }
            } else {
                body.append(&label(tr("正在读取书库…"), "dim-label"));
            }
            return;
        };
        match section {
            Section::Favorites => self.favorites(body, &state, &sources),
            Section::Pictures => self.pictures(body, &state),
            Section::Updates => self.following(body, &state),
            Section::Downloads => self.downloads(body, &state),
            _ => unreachable!(),
        }
    }

    pub(super) fn detail_tools(
        self: &Rc<Self>,
        body: &gtk::Box,
        d: &Detail,
        read: bool,
        remote: bool,
    ) {
        let bar = gtk::Box::new(Horizontal, 12);
        bar.set_halign(gtk::Align::Center);
        let work = d.book.work();
        let star = gtk::Button::with_label(tr("本地收藏"));
        let weak = Rc::downgrade(self);
        star.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.favorite_detail(&work)
            }
        });
        bar.append(&star);
        if remote {
            let book = d.book.clone();
            let remote = gtk::Button::with_label(tr("网络收藏"));
            let weak = Rc::downgrade(self);
            remote.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.remote_dialog(&book)
                }
            });
            bar.append(&remote);
        }
        if d.archives || (read && !d.chapters.is_empty()) {
            let book = d.book.clone();
            let chapters = if read { d.chapters.clone() } else { vec![] };
            let archives = d.archives;
            let title = if chapters.is_empty() {
                tr("整包下载")
            } else {
                tr("下载章节")
            };
            bar.append(&self.tool("folder-download-symbolic", title, move |ui| {
                ui.choose_download(&book, &chapters, archives, title)
            }));
        }
        body.append(&bar);
    }

    pub(in crate::ui) fn collection_read(self: &Rc<Self>, key: &str, id: &str, visit: &str) {
        if self.library.borrow().state.profile.private_reading {
            return;
        }
        if key == LOCAL && !self.library.borrow().state.favorites.contains(id) {
            return;
        }
        if self.snapshot().is_some_and(|s| {
            !s.favorites
                .iter()
                .any(|e| e.book.key == key && e.book.id == id)
        }) && !self.desk().saving.get()
        {
            return;
        }
        self.edit(json!({"op":"read","key":key,"id":id,"visit":visit}));
    }

    pub(in crate::ui) fn refresh_downloads(self: &Rc<Self>) {
        self.edit(json!({"op":"library"}));
    }

    pub(in crate::ui) fn favorite_history(&self) -> Option<std::collections::BTreeSet<String>> {
        let library = self.library.borrow();
        let local = library.state.favorites.clone();
        if library.state.online.progress.is_empty() {
            return Some(local);
        }
        // Never interpret a missing or stale favorites snapshot as empty.
        if self.sources.failed.get()
            || self.desk().error.get()
            || self.desk().saving.get()
            || !self.desk().edits.borrow().is_empty()
        {
            return None;
        }
        Some(self.snapshot()?.favorite_history(local))
    }

    fn history_book(&self, id: &str) -> Option<Book> {
        self.library
            .borrow()
            .state
            .online
            .book(id)
            .or_else(|| self.snapshot()?.history_book(id).cloned())
    }

    // Query the shared source catalog at most once per view and never
    // for a list containing only local files.
    pub(in crate::ui) fn history_captions(&self) -> impl Fn(&str) -> (String, String) + '_ {
        let sources = std::cell::OnceCell::new();
        move |id| {
            let library = self.library.borrow();
            if !library.state.online.progress.contains_key(id) {
                return (library.display_name(id).to_owned(), id.to_owned());
            }
            let Some(book) = self.history_book(id) else {
                return (tr("待匹配的在线漫画").into(), id.chars().take(8).collect());
            };
            let source = sources
                .get_or_init(|| self.sources.state())
                .as_ref()
                .and_then(|state| state.items.iter().find(|s| s.key == book.key))
                .map_or(book.key, |s| s.name.clone());
            (book.title, source)
        }
    }

    pub(in crate::ui) fn resume_history(self: &Rc<Self>, id: &str) {
        if !self.library.borrow().state.online.progress.contains_key(id) {
            if self.library.borrow().books.iter().any(|book| book == id) {
                self.read(id, "resume");
            }
            return;
        }
        if self.snapshot().is_none() && !self.desk().error.get() && !self.sources.failed.get() {
            let id = id.to_owned();
            // Opening the shelf may refresh Home. Honor that first click
            // unless the user navigated away or locked the application.
            let page = self.nav.borrow().page.clone();
            self.change_library(Value::Null, move |ui, _| {
                if ui.nav.borrow().page == page && !ui.privacy.hidden() {
                    ui.resume_history(&id);
                }
            });
            return;
        }
        let Some(book) = self.history_book(id) else {
            self.warn(
                tr("进度已保留。请打开原漫画源中的作品详情以匹配章节。"),
                false,
            );
            return;
        };
        let work = book.work();
        let offline = self.snapshot().is_some_and(|state| {
            state.can_resume_offline(&work, self.library.borrow().state.online.resume(&work))
        });
        if !offline
            && !self.sources.state().is_some_and(|s| {
                s.items
                    .iter()
                    .any(|item| item.enabled && item.key == work.key)
            })
        {
            // The details page offers source management. Never switch to
            // another source with a matching title or numeric work ID.
            self.navigate(Page::Online(work), Some(id.to_owned()));
            return;
        }
        self.open_saved(&book, None, None, offline);
    }

    fn open_saved(
        self: &Rc<Self>,
        book: &Book,
        chapter: Option<&Chapter>,
        page: Option<u32>,
        offline: bool,
    ) {
        if book.key == LOCAL {
            if self.library.borrow().books.contains(&book.id) {
                self.read(&book.id, &book.id);
            } else {
                self.warn(tr("找不到书库副本。"), false);
            }
            return;
        }
        let work = book.work();
        let chapter = chapter.cloned();
        let op = if offline { "offlineDetail" } else { "detail" };
        let lane = "collection-open";
        self.warn(tr("正在打开漫画…"), false);
        self.request(
            json!({"op":op,"key":work.key,"id":work.id,"lane":lane}),
            move |ui, result: Result<Detail, String>| {
                let result = result.and_then(|d| {
                    if d.book.work() != work {
                        return Err("wrong_source".into());
                    }
                    Reading::resolve(
                        d,
                        &ui.library.borrow().state.online.marks(&work),
                        chapter.as_ref().map(|ch| (ch, page)),
                        offline,
                    )
                });
                match result {
                    Ok(reading) => {
                        let focus = if ui.nav.borrow().page == Page::List(Section::Home) {
                            "resume".into()
                        } else {
                            work.identity()
                        };
                        ui.navigate(Page::OnlineRead(reading), Some(focus));
                    }
                    Err(code) => {
                        if offline {
                            ui.change_library(json!({"op":"library"}), move |ui, _| {
                                ui.toast(message(&code))
                            });
                        } else {
                            ui.warn(message(&code), false);
                        }
                    }
                }
            },
        );
    }
}

fn checklist(
    labels: &[String],
    title: &str,
    changed: impl Fn(bool) + 'static,
) -> (gtk::Box, Rc<RefCell<Vec<bool>>>) {
    let changed = Rc::new(changed);
    // A ListView recycles off-screen checkboxes even for long series.
    let titles = gtk::StringList::new(&[]);
    for label in labels {
        titles.append(label);
    }
    let selected = Rc::new(RefCell::new(vec![false; labels.len()]));
    let factory = gtk::SignalListItemFactory::new();
    factory.connect_setup(glib::clone!(
        #[strong]
        changed,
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
                #[strong]
                changed,
                move |check| {
                    let mut values = selected.borrow_mut();
                    let Some(value) = values.get_mut(item.position() as usize) else {
                        return;
                    };
                    let active = check.is_active();
                    // Recycling a list item binds its previous selection to the widget.
                    if *value != active {
                        *value = active;
                        changed(active || values.contains(&true));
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
    let all = gtk::CheckButton::with_label(title);
    all.connect_toggled(glib::clone!(
        #[strong]
        selected,
        move |check| {
            selected.borrow_mut().fill(check.is_active());
            changed(check.is_active());
            titles.items_changed(0, titles.n_items(), titles.n_items());
        }
    ));
    let box_ = gtk::Box::new(Vertical, 12);
    box_.append(&all);
    box_.append(&scroll);
    (box_, selected)
}
