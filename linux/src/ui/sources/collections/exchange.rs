//! File paths come only from the system file dialog. A JSON document can
//! describe books but cannot install scripts or authorize access to files.
use super::*;
use std::{io::Read, path::Path};

const MAX_IMPORT: u64 = 16 * 1024 * 1024;

pub(super) fn read_folder(path: &Path) -> Result<String, String> {
    if !path.is_file() {
        return Err("invalid_arguments".into());
    }
    let file = std::fs::File::open(path).map_err(|_| "storage")?;
    let mut data = String::new();
    file.take(MAX_IMPORT + 1)
        .read_to_string(&mut data)
        .map_err(|_| "invalid_arguments")?;
    if data.len() as u64 > MAX_IMPORT {
        return Err("limit".into());
    }
    Ok(data)
}

impl Ui {
    pub(super) fn tools_menu(
        self: &Rc<Self>,
        title: &str,
        items: &[(&'static str, &'static str)],
        chosen: impl Fn(&Rc<Self>, &str) + 'static,
    ) -> gtk::MenuButton {
        let actions = gio::SimpleActionGroup::new();
        let model = gio::Menu::new();
        let chosen = Rc::new(chosen);
        for &(key, label) in items {
            let item = gio::SimpleAction::new(key, None);
            let weak = Rc::downgrade(self);
            let callback = chosen.clone();
            item.connect_activate(move |_, _| {
                if let Some(ui) = weak.upgrade() {
                    callback(&ui, key);
                }
            });
            actions.add_action(&item);
            model.append(Some(label), Some(&format!("tools.{key}")));
        }
        let pop = gtk::PopoverMenu::from_model(Some(&model));
        let weak = Rc::downgrade(self);
        pop.connect_show(move |popup| {
            if let Some(ui) = weak.upgrade() {
                ui.menu.set(Some(popup));
            }
        });
        let weak = Rc::downgrade(self);
        pop.connect_closed(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.menu.set(None);
            }
        });
        let button = gtk::MenuButton::builder()
            .popover(&pop)
            .icon_name("view-more-symbolic")
            .tooltip_text(title)
            .css_classes(["flat"])
            .valign(gtk::Align::Center)
            .build();
        button.insert_action_group("tools", Some(&actions));
        name(&button, title);
        button
    }

    pub(super) fn folder_menu(
        self: &Rc<Self>,
        folder: &str,
        state: &Collection,
    ) -> gtk::MenuButton {
        let mut items = vec![("import", tr("导入收藏夹"))];
        if !folder.is_empty() {
            items.push(("export", tr("导出收藏夹")));
            if state.folders.len() > 1 && state.favorites.iter().any(|e| e.folder == folder) {
                items.push(("transfer", tr("批量移动或复制")));
            }
            if folder != DEFAULT {
                items.push(("rename", tr("重命名收藏夹")));
                items.push(("delete", tr("删除收藏夹")));
            }
        }
        let folder = folder.to_owned();
        self.tools_menu(tr("收藏夹操作"), &items, move |ui, cmd| {
            let name = folder.clone();
            match cmd {
                "import" => ui.import_folder(),
                "export" => ui.export_folder(&folder),
                "transfer" => ui.transfer(&folder),
                "rename" => ui.edit_name(tr("重命名收藏夹"), &folder, move |ui, target| {
                    ui.edit_folder(&name, Some(target))
                }),
                "delete" => ui.confirm(
                    tr("删除收藏夹？"),
                    &tr_format!(
                        "「{folder}」中的漫画将移到默认收藏。",
                        "「{folder}」中的漫畫將移到默認收藏。",
                        "Comics from “{folder}” will move to the default folder."
                    ),
                    tr("删除收藏夹"),
                    move |ui| ui.edit_folder(&name, None),
                ),
                _ => {}
            }
        })
    }

    fn edit_folder(self: &Rc<Self>, old: &str, target: Option<String>) {
        let req = if let Some(name) = target.as_ref() {
            json!({"op":"folder","folder":old,"name":name})
        } else {
            json!({"op":"removeFolder","folder":old})
        };
        let view = self.view_state();
        let old = old.to_owned();
        self.change_library(req, move |ui, _| {
            let name = target.unwrap_or_else(|| DEFAULT.to_owned());
            view.borrow_mut().collection.folder = name.clone();
            let mut lib = ui.library.borrow_mut();
            if lib.state.favorite_folder == old || lib.state.follow_folder == old {
                if let Err(msg) = lib.save(|s| {
                    if s.favorite_folder == old {
                        s.favorite_folder = name.clone();
                    }
                    if s.follow_folder == old {
                        s.follow_folder = name;
                    }
                }) {
                    ui.toast(msg);
                }
            }
        });
    }

    pub(super) fn save_as(self: &Rc<Self>, title: &str, name: &str, data: Vec<u8>) {
        let dialog = gtk::FileDialog::builder()
            .title(title)
            .initial_name(name)
            .modal(true)
            .build();
        let ui = self.clone();
        glib::spawn_future_local(async move {
            let Ok(file) = dialog.save_future(Some(&ui.window)).await else {
                return;
            };
            if ui.closed.get() {
                return;
            }
            let result = file
                .replace_contents_future(
                    data,
                    None,
                    false,
                    gio::FileCreateFlags::PRIVATE | gio::FileCreateFlags::REPLACE_DESTINATION,
                )
                .await;
            ui.toast(if result.is_ok() {
                tr("文件已保存")
            } else {
                tr("保存失败，请检查磁盘空间和文件权限。")
            });
        });
    }

    // Either the Android reading list or the corresponding book can be
    // imported first. Only attach IDs already discovered by the local library.
    pub(in crate::ui) fn attach_imports(&self, imports: &[(String, String)]) {
        if let Some(data) = self.snapshot() {
            self.attach_local_favorites(&data, |e| imports.iter().any(|(id, _)| *id == e.book.id));
        }
    }

    fn attach_local_favorites(
        &self,
        data: &Collection,
        relevant: impl Fn(&collection::Favorite) -> bool,
    ) {
        let mut lib = self.library.borrow_mut();
        let ids: Vec<_> = data
            .favorites
            .iter()
            .filter(|e| {
                e.book.key == LOCAL
                    && relevant(e)
                    && lib.books.contains(&e.book.id)
                    && !lib.state.favorites.contains(&e.book.id)
            })
            .map(|e| e.book.id.clone())
            .collect();
        if !ids.is_empty() {
            if let Err(msg) = lib.save(|state| state.favorites.extend(ids)) {
                self.toast(msg);
            }
        }
    }

    fn import_folder(self: &Rc<Self>) {
        let dialog = gtk::FileDialog::builder()
            .title(tr("导入收藏夹"))
            .accept_label(tr("导入"))
            .modal(true)
            .build();
        let filter = gtk::FileFilter::new();
        filter.set_name(Some(tr("收藏夹 JSON")));
        filter.add_suffix("json");
        let filters = gio::ListStore::new::<gtk::FileFilter>();
        filters.append(&filter);
        dialog.set_filters(Some(&filters));
        dialog.set_default_filter(Some(&filter));
        let ui = self.clone();
        let view = self.view_state();
        glib::spawn_future_local(async move {
            let Ok(file) = dialog.open_future(Some(&ui.window)).await else {
                return;
            };
            let Some(path) = file.path() else {
                ui.toast(tr("请选择可从本机读取的 JSON 文件。"));
                return;
            };
            let result = gio::spawn_blocking(move || read_folder(&path)).await;
            if ui.closed.get() {
                return;
            }
            match result {
                Ok(Ok(content)) => ui.change_library(
                    json!({"op":"importFolder","content":content}),
                    move |ui, data| {
                        view.borrow_mut().collection.folder = data.imported.clone();
                        ui.attach_local_favorites(data, |e| e.folder == data.imported);
                        ui.toast(tr("已导入新的收藏夹"));
                    },
                ),
                Ok(Err(code)) => ui.toast(message(&code)),
                Err(_) => ui.toast(message("storage")),
            }
        });
    }

    fn export_folder(self: &Rc<Self>, folder: &str) {
        self.source_call(
            json!({"op":"exportFolder","folder":folder}),
            |ui, result: Value| {
                if let Some(text) = result["content"].as_str() {
                    ui.save_as(tr("导出收藏夹"), "favorites.json", text.as_bytes().to_vec());
                } else {
                    ui.toast(tr("无法导出此收藏夹。"));
                }
            },
        );
    }

    fn transfer(self: &Rc<Self>, from: &str) {
        let Some(state) = self.snapshot() else { return };
        let folders = state
            .folders
            .iter()
            .filter(|f| *f != from)
            .cloned()
            .collect::<Vec<_>>();
        let mut titles = vec![];
        let mut books = vec![];
        for entry in state.favorites.iter().filter(|e| e.folder == from) {
            let book = &entry.book;
            titles.push(
                if book.key == LOCAL && self.library.borrow().books.contains(&book.id) {
                    self.library.borrow().display_name(&book.id).to_owned()
                } else {
                    format!("{} · {}", book.title, book.key)
                },
            );
            books.push(json!({"key":book.key,"id":book.id}));
        }
        let (content, selected) = checklist(&titles, tr("选择全部漫画"), |_| {});
        let rows = list();
        let picker = adw::ComboRow::builder()
            .title(tr("目标收藏夹"))
            .use_markup(false)
            .model(&gtk::StringList::new(
                &folders.iter().map(String::as_str).collect::<Vec<_>>(),
            ))
            .build();
        let copy = adw::SwitchRow::builder()
            .title(tr("复制并保留原收藏"))
            .build();
        rows.append(&picker);
        rows.append(&copy);
        content.prepend(&rows);
        let d = dialog(tr("批量移动或复制"), &content, tr("确定"));
        let from = from.to_owned();
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await != "apply" || ui.closed.get() {
                return;
            }
            let Some(folder) = folders.get(picker.selected() as usize) else {
                return;
            };
            let books = books
                .into_iter()
                .zip(selected.borrow().iter())
                .filter_map(|(b, yes)| yes.then_some(b))
                .collect::<Vec<_>>();
            if books.is_empty() {
                ui.toast(tr("请选择至少一本漫画。"));
                return;
            }
            let req = json!({"op":"transfer","from":from,"folder":folder,"books":books,"copy":copy.is_active()});
            let target = folder.clone();
            let view = ui.view_state();
            ui.change_library(req, move |ui, _| {
                view.borrow_mut().collection.folder = target;
                ui.toast(tr("已更新收藏夹"));
            });
        });
    }

    pub(super) fn sync_folder(self: &Rc<Self>, key: &str, folder: &str, initial: &str) {
        let rows = list();
        let input = adw::EntryRow::builder()
            .title(tr("本地收藏夹名称"))
            .text(initial)
            .build();
        let count = adw::SpinRow::with_range(0., 200., 1.);
        count.set_title(tr("同步数量（0 表示全部）"));
        rows.append(&input);
        rows.append(&count);
        let d = dialog(tr("同步到本地收藏"), &rows, tr("确认同步"));
        d.set_body(tr(
            "仅添加缺少的漫画，保留已有收藏。选择新名称，或输入上次同步到的收藏夹名称。",
        ));
        let (key, folder) = (key.to_owned(), folder.to_owned());
        let ui = self.clone();
        glib::spawn_future_local(async move {
            if d.choose_future(Some(&ui.window)).await != "apply" || ui.closed.get() {
                return;
            }
            let mut req =
                json!({"op":"syncFolder","key":key,"folder":folder,"name":input.text().trim()});
            if count.value() > 0. {
                req["limit"] = json!(count.value() as u32);
            }
            // Keep cancellation and long network work out of the local edit queue.
            ui.source_task(
                true,
                move |shelf| perform::<Collection>(&shelf, req),
                |ui, result| {
                    match result {
                        Ok(data) => {
                            let count = data.added;
                            ui.publish(Rc::new(data));
                            ui.toast(&tr_format!(
                                "已加入 {count} 部漫画",
                                "已加入 {count} 部漫畫",
                                "Added {count} comics"
                            ));
                        }
                        Err(code) => {
                            // Earlier pages may have already been saved.
                            ui.edit(json!({"op":"library"}));
                            ui.warn(message(&code), false);
                        }
                    }
                },
            );
        });
    }
}
