use super::*;
use serde::Deserialize;

#[derive(Deserialize)]
pub(super) struct Setting {
    key: String,
    title: String,
    #[serde(rename = "type")]
    kind: String,
    value: String,
    #[serde(default)]
    options: Vec<Choice>,
    #[serde(default, rename = "buttonText")]
    button: String,
}

#[derive(Deserialize)]
struct Choice {
    value: String,
    text: String,
}

impl Ui {
    pub(in crate::ui) fn source_settings(self: &Rc<Self>, body: &gtk::Box, key: &str) {
        let Some(state) = self.source_state(body) else {
            return;
        };
        let Some(source) = state
            .items
            .into_iter()
            .find(|s| state.external && s.key == key && s.enabled && s.builtin.is_empty())
        else {
            self.empty(body, Section::Sources, tr("请先启用对应的脚本漫画源。"));
            return;
        };
        let group = group(body, tr("脚本选项"));
        if !state.persistent {
            group.set_description(Some(tr("系统密钥环不可用，设置仅在本次运行有效。")));
        }
        // A mutation already returns the updated settings, including any
        // changes made by a callback. Never run a callback while rendering.
        if let Some(settings) = self.sources.settings.take() {
            self.setting_rows(&group, &source, settings);
            return;
        }
        let loading = row(tr("正在读取设置…"), "");
        group.add(&loading);
        let request = json!({"op":"settings","key":key,"scriptDigest":source.script_digest});
        self.source_task(
            false,
            move |shelf| perform(&shelf, request),
            move |ui, result| {
                group.remove(&loading);
                match result {
                    Ok(settings) => ui.setting_rows(&group, &source, settings),
                    Err(code) => group.add(&ui.action(
                        tr("重试"),
                        message(&code),
                        "view-refresh-symbolic",
                        |ui| ui.refresh(),
                    )),
                }
            },
        );
    }

    fn setting_rows(
        self: &Rc<Self>,
        group: &adw::PreferencesGroup,
        source: &Source,
        settings: Vec<Setting>,
    ) {
        if settings.is_empty() {
            group.add(&row(tr("此漫画源没有可用设置"), ""));
        }
        for field in settings {
            let weak = Rc::downgrade(self);
            let key = source.key.clone();
            let digest = source.script_digest.clone();
            let save = move |input: &str| {
                if let Some(ui) = weak.upgrade() {
                    let request = json!({"op":"setting","key":key,"scriptDigest":digest,"field":field.key,"input":input});
                    ui.source_call(request, |ui, settings| {
                        ui.sources.settings.replace(Some(settings));
                        ui.refresh();
                    });
                }
            };
            match field.kind.as_str() {
                "switch" => {
                    let row = adw::SwitchRow::builder()
                        .use_markup(false)
                        .title(field.title)
                        .active(field.value == "true")
                        .build();
                    row.connect_active_notify(move |row| {
                        save(if row.is_active() { "true" } else { "false" })
                    });
                    group.add(&row);
                }
                "select" => {
                    let index = field
                        .options
                        .iter()
                        .position(|choice| choice.value == field.value)
                        .map_or(gtk::INVALID_LIST_POSITION, |i| i as u32);
                    let names: Vec<_> = field.options.iter().map(|c| c.text.as_str()).collect();
                    let row = adw::ComboRow::builder()
                        .use_markup(false)
                        .title(field.title)
                        .model(&gtk::StringList::new(&names))
                        .selected(index)
                        .build();
                    row.connect_selected_notify(move |row| {
                        if let Some(choice) = field.options.get(row.selected() as usize) {
                            save(&choice.value);
                        }
                    });
                    group.add(&row);
                }
                "input" => {
                    // Source-defined inputs can contain API tokens.
                    let row = adw::PasswordEntryRow::builder()
                        .use_markup(false)
                        .title(field.title)
                        .text(field.value)
                        .show_apply_button(true)
                        .build();
                    let back = self.back.downgrade();
                    row.connect_apply(move |row| {
                        // GtkText must finish editing before the form is disabled.
                        if let Some(back) = back.upgrade() {
                            back.grab_focus();
                        }
                        save(&row.text());
                    });
                    group.add(&row);
                }
                "callback" => {
                    let row = row(&field.title, "");
                    let button = gtk::Button::with_label(if field.button.is_empty() {
                        tr("执行")
                    } else {
                        &field.button
                    });
                    button.set_valign(gtk::Align::Center);
                    button.connect_clicked(move |_| save(""));
                    row.add_suffix(&button);
                    row.set_activatable_widget(Some(&button));
                    group.add(&row);
                }
                _ => {}
            }
        }
    }

    pub(super) fn edit_script(self: &Rc<Self>, key: String) {
        #[derive(Deserialize)]
        struct Script {
            script: String,
        }
        self.source_call(
            json!({"op":"script","key":key}),
            move |ui, reply: Script| {
                let dialog = adw::Dialog::builder()
                    .title(tr("编辑脚本"))
                    .content_width(760)
                    .content_height(640)
                    .build();
                let toolbar = adw::ToolbarView::new();
                let header = adw::HeaderBar::builder()
                    .show_end_title_buttons(false)
                    .show_start_title_buttons(false)
                    .build();
                let cancel = gtk::Button::with_label(tr("取消"));
                let save = gtk::Button::with_label(tr("保存"));
                save.add_css_class("suggested-action");
                header.pack_start(&cancel);
                header.pack_end(&save);
                toolbar.add_top_bar(&header);
                let warning = adw::Banner::builder()
                    .title(tr("保存前需确认允许访问的站点。更新后请重新登录和授权。"))
                    .revealed(true)
                    .build();
                toolbar.add_top_bar(&warning);
                let editor = gtk::TextView::builder()
                    .monospace(true)
                    .wrap_mode(gtk::WrapMode::WordChar)
                    .accepts_tab(false)
                    .left_margin(12)
                    .right_margin(12)
                    .top_margin(12)
                    .bottom_margin(12)
                    .build();
                name(&editor, tr("漫画源脚本"));
                editor.buffer().set_text(&reply.script);
                toolbar.set_content(Some(
                    &gtk::ScrolledWindow::builder()
                        .child(&editor)
                        .vexpand(true)
                        .build(),
                ));
                dialog.set_child(Some(&toolbar));
                dialog.set_focus(Some(&editor));
                let close = dialog.downgrade();
                cancel.connect_clicked(move |_| {
                    if let Some(dialog) = close.upgrade() {
                        dialog.close();
                    }
                });
                let weak = Rc::downgrade(ui);
                let close = dialog.downgrade();
                save.connect_clicked(move |_| {
                    if let (Some(ui), Some(dialog)) = (weak.upgrade(), close.upgrade()) {
                        let buffer = editor.buffer();
                        let (start, end) = buffer.bounds();
                        let script = buffer.text(&start, &end, false);
                        dialog.close();
                        ui.prepare(json!({"op":"prepare","key":key,"script":script.as_str()}));
                    }
                });
                dialog.present(Some(&ui.window));
            },
        );
    }
}
