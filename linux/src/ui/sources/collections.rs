//! The shared shelf serializes durable changes. The GTK thread only owns UI
//! snapshots. Long transfers and update checks never block navigation or edits.
mod downloads;
mod favorites;
mod pictures;
mod remote;
mod updates;

use super::*;
use crate::browse::Chapter;
use crate::collection::{self, Collection, Job, Picture, Remote, Status, DEFAULT, LOCAL};
use std::collections::VecDeque;

type Change = (Value, Box<dyn FnOnce(&Rc<Ui>, &Collection)>);

#[derive(Default)]
pub(super) struct Desk {
    data: RefCell<Option<Rc<Collection>>>,
    error: Cell<bool>,
    saving: Cell<bool>,
    edits: RefCell<VecDeque<Change>>,
    downloading: Cell<bool>,
    halted: Cell<bool>,
    checking: Cell<bool>,
    notification: RefCell<Option<String>>,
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
    d.add_response("cancel", "取消");
    d.add_response("apply", accept);
    d.set_response_appearance("apply", adw::ResponseAppearance::Suggested);
    d
}

impl Ui {
    fn desk(&self) -> &Desk {
        &self.sources.collection
    }
    fn snapshot(&self) -> Option<Rc<Collection>> {
        self.desk().data.borrow().clone()
    }
    pub(in crate::ui) fn start_collection(self: &Rc<Self>) {
        self.install_update_actions();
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
            }),
        ));
        self.drain_changes();
    }

    pub(in crate::ui) fn sync_stars(self: &Rc<Self>) {
        self.change_library(Value::Null, |_, _| {});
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
                lib.state
                    .favorites
                    .iter()
                    .map(|id| (id.clone(), lib.display_name(id).to_owned()))
                    .collect(),
            )
        } else {
            None
        };
        self.desk().saving.set(true);
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let result = gio::spawn_blocking(move || {
                if request.is_null() {
                    collection::reconcile(&shelf, stars)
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
                    ui.publish(data);
                    if let Some(state) = ui.snapshot() {
                        done(&ui, &state);
                    }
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

    fn publish(&self, data: Collection) {
        if self
            .snapshot()
            .is_none_or(|old| old.revision <= data.revision)
        {
            self.desk().data.replace(Some(Rc::new(data)));
            self.desk().error.set(false);
        }
    }

    fn refresh_collection(self: &Rc<Self>) {
        if matches!(
            self.nav.borrow().page,
            Page::List(
                Section::Favorites | Section::Pictures | Section::Updates | Section::Downloads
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
        d.add_response("cancel", "取消");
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
            .title("文件夹名称")
            .text(current)
            .activates_default(true)
            .build();
        rows.append(&input);
        let d = dialog(heading, &rows, "保存");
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
                    "重新读取书库",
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
                        "还没有本地收藏",
                        false,
                    );
                }
            } else {
                body.append(&label("正在读取书库…", "dim-label"));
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
        let star = gtk::Button::with_label("本地收藏");
        let weak = Rc::downgrade(self);
        star.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.favorite_detail(&work)
            }
        });
        bar.append(&star);
        if remote {
            let book = d.book.clone();
            let remote = gtk::Button::with_label("网络收藏");
            let weak = Rc::downgrade(self);
            remote.connect_clicked(move |_| {
                if let Some(ui) = weak.upgrade() {
                    ui.remote_dialog(&book)
                }
            });
            bar.append(&remote);
        }
        if read && !d.chapters.is_empty() {
            let book = d.book.clone();
            let chapters = d.chapters.clone();
            bar.append(
                &self.tool("folder-download-symbolic", "下载章节", move |ui| {
                    ui.choose_download(&book, &chapters)
                }),
            );
        }
        body.append(&bar);
    }

    pub(in crate::ui) fn collection_read(self: &Rc<Self>, key: &str, id: &str) {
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
        self.edit(json!({"op":"read","key":key,"id":id}));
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
                self.warn("找不到书库副本。", false);
            }
            return;
        }
        let work = book.work();
        let chapter = chapter.cloned();
        let op = if offline { "offlineDetail" } else { "detail" };
        let lane = "collection-open";
        let progress = self
            .library
            .borrow()
            .state
            .online
            .progress
            .get(&work.identity())
            .cloned();
        self.warn("正在打开漫画…", false);
        self.request(
            json!({"op":op,"key":work.key,"id":work.id,"lane":lane}),
            move |ui, result: Result<Detail, String>| {
                let result = result.and_then(|d| {
                    if d.book.work() != work {
                        return Err("wrong_source".into());
                    }
                    Reading::resolve(
                        d,
                        progress.as_ref(),
                        chapter.as_ref().map(|ch| (ch, page)),
                        offline,
                    )
                });
                match result {
                    Ok(reading) => ui.navigate(Page::OnlineRead(reading), Some(work.identity())),
                    Err(code) => ui.warn(message(&code), false),
                }
            },
        );
    }
}
