mod profile;
use super::*;
use crate::modules::{self, Layout, Source, View, DAILY, LIMITS};

impl Ui {
    pub(super) fn settings(self: &Rc<Self>) {
        let page = adw::PreferencesPage::builder().vexpand(true).build();
        self.view.append(&page);
        let reading = adw::PreferencesGroup::builder().title(tr("阅读器")).build();
        let auto_hide = adw::SwitchRow::builder()
            .title(tr("自动隐藏工具栏"))
            .subtitle(tr("静置后隐藏。移动指针、轻点页面或按 Tab 显示。"))
            .active(self.library.borrow().state.auto_hide)
            .build();
        let mode = self.library.borrow().state.mode.picker();
        reading.add(&mode);
        reading.add(&auto_hide);
        page.add(&reading);
        let collection = adw::PreferencesGroup::builder()
            .title(tr("收藏与追更"))
            .build();
        let pickers = self.collection_pickers();
        let direct = adw::SwitchRow::builder()
            .title(tr("点按收藏封面直接阅读"))
            .active(self.library.borrow().state.direct_read)
            .build();
        let automatic = adw::SwitchRow::builder()
            .title(tr("自动检查追更"))
            .subtitle(tr("应用启动时和运行期间每小时检查一次。"))
            .active(self.library.borrow().state.automatic_updates)
            .build();
        let notify = adw::SwitchRow::builder()
            .title(tr("新章节桌面通知"))
            .subtitle(tr("不影响手动检查。通知会显示漫画标题。"))
            .active(self.library.borrow().state.notify_updates)
            .build();
        for row in &pickers {
            collection.add(row);
        }
        collection.add(&direct);
        collection.add(&automatic);
        collection.add(&notify);
        page.add(&collection);
        let profile = profile::Editor::add(self, &page);
        // The in-memory shelf catalog is safe to inspect while editing. Do not
        // run scripts or fetch an online preview until the saved home is visible.
        let layout = self.library.borrow().state.layout.clone();
        let installed = self.sources.state().map_or_else(Vec::new, |s| s.items);
        // Only offer channels already loaded by this authorized instance.
        let discover = self.nav.borrow().history.iter().rev().find_map(|place| {
            let view = place.browse.borrow();
            let saved = view.home.get(DAILY)?;
            (layout.permits(&saved.access, "read", false, &installed) && !saved.channels.is_empty())
                .then(|| (saved.access.scope.clone(), saved.channels.clone()))
        });
        let draft = Rc::new(ModuleDraft {
            layout: RefCell::new(layout),
            installed,
            discover,
        });
        let group = adw::PreferencesGroup::builder()
            .title(tr("首页模块"))
            .description(tr(
                "可选本地书目或已启用的漫画源。选择漫画源后，保存并返回首页才会加载。更换来源需重新授权。",
            ))
            .build();
        let rows = gtk::ListBox::new();
        rows.set_selection_mode(gtk::SelectionMode::None);
        rows.add_css_class("boxed-list");
        group.add(&rows);
        page.add(&group);
        edit_rows(&rows, &draft, None);
        let buttons = gtk::Box::new(Horizontal, 6);
        let reset = gtk::Button::with_label(tr("恢复默认"));
        let cancel = gtk::Button::builder()
            .label(tr("取消"))
            .action_name("win.back")
            .build();
        let save = gtk::Button::with_label(tr("保存"));
        save.add_css_class("suggested-action");
        save.set_sensitive(!self.library.borrow().read_only);
        reset.connect_clicked(glib::clone!(
            #[strong]
            draft,
            #[weak]
            rows,
            #[weak]
            mode,
            #[strong]
            pickers,
            #[weak]
            direct,
            #[weak]
            automatic,
            #[weak]
            notify,
            #[weak]
            auto_hide,
            #[strong]
            profile,
            move |_| {
                auto_hide.set_active(true);
                profile.reset();
                for row in &pickers {
                    row.set_selected(0);
                }
                direct.set_active(false);
                automatic.set_active(false);
                notify.set_active(false);
                mode.set_selected(0);
                draft.layout.replace(Layout::default());
                edit_rows(&rows, &draft, None);
            }
        ));
        save.connect_clicked(glib::clone!(
            #[weak(rename_to=ui)]
            self,
            #[weak]
            mode,
            #[strong]
            pickers,
            #[weak]
            direct,
            #[weak]
            automatic,
            #[weak]
            notify,
            #[weak]
            auto_hide,
            #[strong]
            profile,
            move |_| {
                let [order, insert, favorite, follow] = &pickers;
                let selected = |row: &adw::ComboRow| {
                    row.selected_item()
                        .and_downcast::<gtk::StringObject>()
                        .map(|o| o.string().to_string())
                        .unwrap_or_default()
                };
                if !draft.layout.borrow().valid() {
                    ui.warn(tr("每日推荐最多选择 64 个漫画源和 32 个标签，每个标签不能超过 4096 字节。"), false);
                    return;
                }
                let changed_daily = draft.layout.borrow().modules.get(DAILY)
                    != ui.library.borrow().state.layout.modules.get(DAILY);
                let result = ui.library.borrow_mut().save(|s| {
                    if order.is_sensitive() {
                        s.favorite_folder = selected(favorite);
                        s.follow_folder = if follow.selected() == 0 {
                            String::new()
                        } else {
                            selected(follow)
                        };
                    }
                    profile.apply(&mut s.profile);
                    s.direct_read = direct.is_active();
                    s.layout = draft.layout.borrow().clone();
                    s.auto_hide = auto_hide.is_active();
                    s.automatic_updates = automatic.is_active();
                    s.notify_updates = notify.is_active();
                    s.mode = library::Mode::ALL[mode.selected() as usize];
                });
                match result {
                    Ok(()) => {
                        if changed_daily {
                            ui.daily_batch.set(None);
                        }
                        // A saved revocation drops even cached results on dormant
                        // Home entries in the Back stack. Leave siblings untouched.
                        let layout = draft.layout.borrow();
                        for place in &ui.nav.borrow().history {
                            place.browse.borrow_mut().home.retain(|_, entry| {
                                layout.permits(&entry.access, "read", false, &draft.installed)
                            });
                        }
                        drop(layout);
                        if order.is_sensitive() {
                            ui.save_order(order.selected(), insert.selected());
                        }
                        ui.apply_appearance();
                        ui.configure_network();
                        ui.back();
                        ui.toast(tr("已保存偏好设置"));
                    }
                    Err(msg) => ui.warn(msg, false),
                }
            }
        ));
        buttons.append(&reset);
        buttons.append(&gtk::Box::builder().hexpand(true).build());
        buttons.append(&cancel);
        buttons.append(&save);
        buttons.set_margin_top(12);
        buttons.set_margin_bottom(12);
        buttons.set_margin_start(12);
        buttons.set_margin_end(12);
        self.view.append(&buttons);
        let help = adw::PreferencesGroup::new();
        let shortcuts = adw::ExpanderRow::builder().title(tr("键盘快捷键")).build();
        shortcuts.add_prefix(&gtk::Image::from_icon_name("input-keyboard-symbolic"));
        for (action, binding) in [
            (tr("导入漫画"), "<Control>o"),
            (tr("导入图片文件夹"), "<Control><Shift>o"),
            (tr("搜索"), "<Control>f"),
            (tr("下载"), "<Control>j"),
            (tr("收藏当前页"), "<Control><Shift>d"),
            (tr("切换侧栏"), "F9"),
            (tr("设置"), "<Control>comma"),
            (tr("立即锁定"), "<Control>l"),
            (tr("收藏或取消收藏"), "<Control>d"),
            (tr("返回"), "<Alt>Left"),
            (tr("全屏阅读"), "F11"),
            (tr("显示或隐藏工具栏"), "space"),
            (tr("上一页"), "Page_Up"),
            (tr("下一页"), "Page_Down"),
            (tr("章节与阅读方式"), "g"),
            (tr("上一章"), "bracketleft"),
            (tr("下一章"), "bracketright"),
            (tr("放大"), "plus"),
            (tr("适应窗口"), "0"),
        ] {
            let row = adw::ActionRow::builder().title(action).build();
            row.add_suffix(&gtk::ShortcutLabel::new(binding));
            shortcuts.add_row(&row);
        }
        help.add(&shortcuts);
        help.add(&self.action(
            tr("关于 ReVenera"),
            tr("版本 0.1.0 preview 3"),
            "help-about-symbolic",
            |ui| {
                adw::AboutDialog::builder()
                    .application_name("ReVenera")
                    .application_icon(crate::ID)
                    .version("0.1.0 preview 3")
                    .license_type(gtk::License::Gpl30Only)
                    .website("https://github.com/gwx90/ReVenera-Android/releases")
                    .build()
                    .present(Some(&ui.window));
            },
        ));
        page.add(&help);
    }
}

struct ModuleDraft {
    layout: RefCell<Layout>,
    installed: Vec<crate::sources::Source>,
    discover: Option<(String, Vec<crate::browse::Choice>)>,
}
type Draft = Rc<ModuleDraft>;

fn edit_rows(rows: &gtk::ListBox, draft: &Draft, focus: Option<usize>) {
    while let Some(row) = rows.first_child() {
        rows.remove(&row);
    }
    let layout = draft.layout.borrow().clone();
    for (index, key) in layout.order.iter().enumerate() {
        let title = modules::title(
            key,
            layout.modules.get(key).is_some_and(|m| m.online.is_some()),
        );
        let row = adw::SwitchRow::builder()
            .title(&title)
            .active(!layout.hidden.contains(key))
            .build();
        let id = key.clone();
        row.connect_active_notify(glib::clone!(
            #[strong]
            draft,
            move |toggle| {
                draft
                    .layout
                    .borrow_mut()
                    .set_visible(&id, toggle.is_active());
            }
        ));
        let moves = gtk::Box::new(Horizontal, 0);
        for (target, icon, action) in [
            (index.checked_sub(1), "go-up-symbolic", tr("上移")),
            (
                (index + 1 < layout.order.len()).then_some(index + 1),
                "go-down-symbolic",
                tr("下移"),
            ),
        ] {
            let Some(target) = target else { continue };
            let movement = icon_button(icon, &format!("{action}{title}"));
            movement.add_css_class("flat");
            movement.set_valign(gtk::Align::Center);
            movement.connect_clicked(glib::clone!(
                #[weak]
                rows,
                #[strong]
                draft,
                move |_| {
                    draft.layout.borrow_mut().move_to(index, target);
                    edit_rows(&rows, &draft, Some(target));
                }
            ));
            moves.append(&movement);
        }
        row.add_prefix(&moves);
        rows.append(&row);
        if focus == Some(index) {
            row.grab_focus();
        }
        if let Some(config) = layout.modules.get(key) {
            let editor = module_editor(rows, draft, key, index, config);
            let remove = icon_button(
                "user-trash-symbolic",
                &tr_format!("移除{title}", "移除{title}", "Remove {title}"),
            );
            remove.add_css_class("flat");
            remove.set_valign(gtk::Align::Center);
            let id = key.clone();
            remove.connect_clicked(glib::clone!(
                #[weak]
                rows,
                #[strong]
                draft,
                move |_| {
                    draft.layout.borrow_mut().remove(&id);
                    edit_rows(&rows, &draft, Some(index.saturating_sub(1)));
                }
            ));
            editor.add_suffix(&remove);
            editor.set_expanded(focus == Some(index));
            rows.append(&editor);
        }
    }

    if !layout.can_add(false) {
        rows.append(
            &adw::ActionRow::builder()
                .title(tr("模块数量已达上限"))
                .subtitle(tr("请先移除一个实例，再添加其他模块。"))
                .build(),
        );
        return;
    }
    for (daily, title) in [(true, tr("添加每日推荐")), (false, tr("添加阅读榜"))] {
        if !layout.can_add(daily) {
            continue;
        }
        let add = gtk::Button::builder()
            .label(title)
            .css_classes(["flat"])
            .build();
        add.connect_clicked(glib::clone!(
            #[weak]
            rows,
            #[strong]
            draft,
            move |_| {
                draft.layout.borrow_mut().add(daily);
                let last = draft.layout.borrow().order.len() - 1;
                edit_rows(&rows, &draft, Some(last));
            }
        ));
        rows.append(&add);
    }
}

fn module_editor(
    rows: &gtk::ListBox,
    draft: &Draft,
    key: &str,
    index: usize,
    config: &modules::Config,
) -> adw::ExpanderRow {
    let title = modules::title(key, config.online.is_some());
    let editor = adw::ExpanderRow::builder()
        .title(tr_format!(
            "配置{title}",
            "配置{title}",
            "Configure {title}"
        ))
        .build();
    let mut names = Source::ALL.map(|s| s.title().to_string()).to_vec();
    let mut choices = Vec::new();
    let mut selected = None;
    for (i, installed) in draft.installed.iter().enumerate() {
        if installed.enabled
            && installed.key != "local"
            && (key == DAILY || !installed.ranking.is_empty())
        {
            if config.online.as_ref().is_some_and(|o| o.matches(installed)) {
                selected = Some(names.len());
            }
            names.push(format!("{} · {}", tr("漫画源"), installed.name));
            choices.push(i);
        }
    }
    let current = selected.and_then(|n| draft.installed.get(choices[n - Source::ALL.len()]));
    let selection = selected.unwrap_or_else(|| {
        if config.online.is_some() {
            names.push(tr("原漫画源不可用，请重新选择").into());
            names.len() - 1
        } else {
            config.source as usize
        }
    });
    let source = adw::ComboRow::builder()
        .use_markup(false)
        .title(tr("来源"))
        .model(&gtk::StringList::new(
            &names.iter().map(String::as_str).collect::<Vec<_>>(),
        ))
        .selected(selection as u32)
        .build();
    let view = adw::ComboRow::builder()
        .title(tr("视图"))
        .model(&gtk::StringList::new(&[tr("列表"), tr("网格"), tr("轮播")]))
        .selected(config.view as u32)
        .build();
    let limit = adw::ComboRow::builder()
        .title(tr("显示数量"))
        .model(&gtk::StringList::new(
            &LIMITS
                .map(|n| n.to_string())
                .iter()
                .map(String::as_str)
                .collect::<Vec<_>>(),
        ))
        .selected(LIMITS.iter().position(|n| *n == config.limit).unwrap() as u32)
        .build();
    let id = key.to_owned();
    let grant = adw::SwitchRow::builder()
        .title(tr_format!("授权{title}", "授權{title}", "Allow {title}"))
        .subtitle(match (&config.online, current) {
            (None, _) => tr("允许读取所选来源的书目、打开次数与进度。关闭即可撤销。"),
            (Some(_), None) => tr("原漫画源不可用，请重新选择"),
            _ if key == DAILY => tr(
                "首次授权后首页显示首个发现栏目，可回到这里更换。排除已读、已下载和屏蔽的漫画。",
            ),
            (_, Some(s)) if !s.granted => tr("还需在「发现」中允许此漫画源读取排行榜。"),
            _ => tr("允许此实例查询所选榜单并打开漫画详情。"),
        })
        .sensitive(config.online.is_none() || current.is_some() || config.authorized())
        .active(config.authorized())
        .build();
    editor.add_row(&source);
    if let Some(installed) = current {
        let entries: Vec<_> = if key == DAILY {
            draft
                .discover
                .iter()
                .filter(|(source, _)| *source == installed.key)
                .flat_map(|(_, choices)| choices)
                .map(|c| (c.id.as_str(), c.title.as_str()))
                .collect()
        } else {
            installed.periods().collect()
        };
        if !entries.is_empty() {
            let selected = entries
                .iter()
                .position(|(period, _)| {
                    config
                        .online
                        .as_ref()
                        .is_some_and(|o| o.period.is_empty() || o.period == *period)
                })
                .map_or(gtk::INVALID_LIST_POSITION, |index| index as u32);
            let row = adw::ComboRow::builder()
                .use_markup(false)
                .title(if key == DAILY {
                    tr("栏目")
                } else {
                    tr("榜单")
                })
                .model(&gtk::StringList::new(
                    &entries.iter().map(|(_, name)| *name).collect::<Vec<_>>(),
                ))
                .selected(selected)
                .build();
            let periods: Vec<_> = entries
                .into_iter()
                .map(|(period, _)| period.to_owned())
                .collect();
            row.connect_selected_notify(glib::clone!(
                #[strong]
                draft,
                #[strong]
                id,
                #[weak]
                grant,
                move |row| {
                    if let Some(period) = periods.get(row.selected() as usize) {
                        draft
                            .layout
                            .borrow_mut()
                            .modules
                            .get_mut(&id)
                            .unwrap()
                            .set_period(period);
                        grant.set_active(false);
                    }
                }
            ));
            editor.add_row(&row);
        }
    }
    if let Some(online) = config
        .online
        .as_ref()
        .filter(|_| key == DAILY && current.is_some())
    {
        daily_filters(&editor, draft, online, &grant);
    }
    editor.add_row(&view);
    editor.add_row(&limit);
    editor.add_row(&grant);
    source.connect_selected_notify(glib::clone!(
        #[strong]
        draft,
        #[strong]
        id,
        #[weak]
        rows,
        #[weak]
        grant,
        move |row| {
            let choice = row.selected() as usize;
            let rebuild = {
                let mut layout = draft.layout.borrow_mut();
                let Some(config) = layout.modules.get_mut(&id) else {
                    return;
                };
                if let Some(&source) = Source::ALL.get(choice) {
                    let was_online = config.online.is_some();
                    config.select(source);
                    was_online
                } else if let Some(&i) = choices.get(choice - Source::ALL.len()) {
                    let installed = &draft.installed[i];
                    let period = if id == DAILY {
                        ""
                    } else {
                        installed.periods().next().map_or("", |(id, _)| id)
                    };
                    config.select_online(installed, period);
                    true
                } else {
                    row.set_selected(selection as u32);
                    return;
                }
            };
            grant.set_active(false);
            if rebuild {
                edit_rows(&rows, &draft, Some(index));
            }
        }
    ));
    view.connect_selected_notify(glib::clone!(
        #[strong]
        draft,
        #[strong]
        id,
        move |row| {
            if let Some(&view) =
                [View::List, View::Grid, View::Carousel].get(row.selected() as usize)
            {
                draft.layout.borrow_mut().modules.get_mut(&id).unwrap().view = view;
            }
        }
    ));
    limit.connect_selected_notify(glib::clone!(
        #[strong]
        draft,
        #[strong]
        id,
        move |row| {
            if let Some(&limit) = LIMITS.get(row.selected() as usize) {
                draft
                    .layout
                    .borrow_mut()
                    .modules
                    .get_mut(&id)
                    .unwrap()
                    .limit = limit;
            }
        }
    ));
    grant.connect_active_notify(glib::clone!(
        #[strong]
        draft,
        #[strong]
        id,
        move |toggle| {
            draft
                .layout
                .borrow_mut()
                .modules
                .get_mut(&id)
                .unwrap()
                .authorize(toggle.is_active());
        }
    ));
    if key == DAILY && config.online.is_none() {
        let unread = adw::SwitchRow::builder()
            .title(tr("只推荐未读漫画"))
            .active(config.unread_only)
            .sensitive(config.source != Source::History)
            .build();
        source.connect_selected_notify(glib::clone!(
            #[weak]
            unread,
            move |row| {
                let history = row.selected() == Source::History as u32;
                if history {
                    unread.set_active(false);
                }
                unread.set_sensitive(!history);
            }
        ));
        unread.connect_active_notify(glib::clone!(
            #[strong]
            draft,
            move |toggle| {
                draft
                    .layout
                    .borrow_mut()
                    .modules
                    .get_mut(&id)
                    .unwrap()
                    .unread_only = toggle.is_active();
            }
        ));
        editor.add_row(&unread);
    }
    editor
}

// Choices are local catalog entries. Only the committed Home instance can
// run scripts, and each change below clears its grant before Save.
fn daily_filters(
    editor: &adw::ExpanderRow,
    draft: &Draft,
    online: &modules::Online,
    grant: &adw::SwitchRow,
) {
    let tags = adw::EntryRow::builder()
        .title(tr("推荐标签（可选，用逗号分隔）"))
        .text(online.tags.join(", "))
        .build();
    tags.connect_changed(glib::clone!(
        #[strong]
        draft,
        #[weak]
        grant,
        move |entry| {
            let granted = {
                let mut layout = draft.layout.borrow_mut();
                let Some(config) = layout.modules.get_mut(DAILY) else {
                    return;
                };
                config.set_tags(&entry.text());
                config.authorized()
            };
            grant.set_active(granted);
        }
    ));
    editor.add_row(&tags);
    let mut choices: Vec<_> = draft
        .installed
        .iter()
        .filter(|s| s.enabled && s.key != online.key && s.key != "local")
        .map(|s| (s.key.clone(), s.name.clone()))
        .collect();
    // A disabled, uninstalled or updated source must remain removable.
    for old in &online.extra {
        if !choices.iter().any(|(key, _)| *key == old.key) {
            choices.push((old.key.clone(), old.key.clone()));
        }
    }
    if choices.is_empty() {
        return;
    }
    let group = adw::ExpanderRow::builder()
        .title(tr("附加漫画源"))
        .subtitle(tr(
            "默认使用各源首个发现栏目。填写标签后优先匹配分类，再尝试搜索。",
        ))
        .expanded(choices.len() <= 3)
        .build();
    for (key, name) in choices {
        let saved = online.extra.iter().find(|s| s.key == key);
        let row = adw::SwitchRow::builder()
            .title(tr_format!(
                "同时推荐 · {name}",
                "同時推薦 · {name}",
                "Also include · {name}"
            ))
            .use_markup(false)
            .active(saved.is_some())
            .build();
        if saved.is_some_and(|old| {
            !draft
                .installed
                .iter()
                .any(|s| s.enabled && s.key == key && s.script_digest == old.digest)
        }) {
            row.set_subtitle(tr("原漫画源不可用，请重新选择"));
        }
        row.connect_active_notify(glib::clone!(
            #[strong]
            draft,
            #[weak]
            grant,
            move |toggle| {
                let source = draft.installed.iter().find(|s| s.enabled && s.key == key);
                let available = {
                    let mut layout = draft.layout.borrow_mut();
                    let Some(config) = layout.modules.get_mut(DAILY) else {
                        return;
                    };
                    config.set_extra(&key, source.filter(|_| toggle.is_active()));
                    config
                        .online
                        .as_ref()
                        .and_then(|o| o.sources(&draft.installed))
                        .is_some()
                };
                toggle.set_sensitive(source.is_some());
                if source.is_some() {
                    toggle.set_subtitle("");
                }
                grant.set_active(false);
                grant.set_sensitive(available);
            }
        ));
        group.add_row(&row);
    }
    editor.add_row(&group);
}
