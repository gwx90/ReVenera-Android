use super::*;
use crate::sources::Ranking;

fn period(value: &str) -> (&str, &str) {
    value.split_once('-').unwrap_or((value, value))
}

impl Ui {
    pub(in crate::ui) fn discover_sources(self: &Rc<Self>, body: &gtk::Box) {
        let Some(state) = self.source_state(body) else {
            return;
        };
        let mut group = group(body, "排行榜");
        let manage = icon_button("preferences-system-symbolic", "管理漫画源");
        let weak = Rc::downgrade(self);
        manage.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.select(Section::Sources);
            }
        });
        group.set_header_suffix(Some(&manage));
        let enabled: Vec<_> = state.items.iter().filter(|s| s.enabled).collect();
        let Some(index) = enabled.iter().position(|s| s.key == state.selected) else {
            let (title, code) = if state.items.is_empty() {
                ("添加漫画源", "no_source")
            } else {
                ("选择漫画源", "disabled")
            };
            group.add(
                &self.action(title, message(code), "network-server-symbolic", |ui| {
                    ui.select(Section::Sources)
                }),
            );
            return;
        };
        let s = enabled[index].clone();
        let selector = adw::ComboRow::builder()
            .title("当前漫画源")
            .use_markup(false)
            .model(&gtk::StringList::new(
                &enabled.iter().map(|s| s.name.as_str()).collect::<Vec<_>>(),
            ))
            .selected(index as u32)
            .build();
        let keys: Vec<_> = enabled.iter().map(|s| s.key.clone()).collect();
        let weak = Rc::downgrade(self);
        selector.connect_selected_notify(move |row| {
            if let (Some(ui), Some(key)) = (weak.upgrade(), keys.get(row.selected() as usize)) {
                ui.change(json!({"op":"select","key":key}));
            }
        });
        group.add(&selector);
        let preview = s.ranking.is_empty();
        let requested = self.sources.preview.take();
        if preview {
            group.add(&row(message("no_ranking"), "可以切换到其他漫画源。"));
            if !s.search {
                return;
            }
            let title = if s.builtin == "xkcd" {
                "最新一期"
            } else {
                "作品预览"
            };
            group = super::group(body, title);
            if requested.as_deref() != Some(&s.key) {
                let key = s.key.clone();
                group.add(&self.action(
                    "查看作品",
                    "从当前漫画源请求一本漫画",
                    "view-reveal-symbolic",
                    move |ui| {
                        ui.sources.preview.replace(Some(key.clone()));
                        ui.refresh();
                    },
                ));
                return;
            }
        }
        let op = if preview { "probe" } else { "rank" };
        let mut request = json!({"op":op,"key":s.key});
        if s.ranking.len() > 1 {
            let choices: Vec<_> = s.ranking.iter().map(|v| period(v)).collect();
            let index = {
                let current = self.sources.period.borrow();
                choices
                    .iter()
                    .position(|(id, _)| s.key == current.0 && *id == current.1)
                    .unwrap_or_default()
            };
            request["period"] = json!(choices[index].0);
            let times = adw::ComboRow::builder()
                .title("榜单")
                .use_markup(false)
                .model(&gtk::StringList::new(
                    &choices.iter().map(|(_, label)| *label).collect::<Vec<_>>(),
                ))
                .selected(index as u32)
                .build();
            let periods: Vec<_> = choices.iter().map(|(id, _)| id.to_string()).collect();
            let key = s.key.clone();
            let weak = Rc::downgrade(self);
            times.connect_selected_notify(move |row| {
                if let (Some(ui), Some(id)) = (weak.upgrade(), periods.get(row.selected() as usize))
                {
                    ui.sources.period.replace((key.clone(), id.clone()));
                    ui.refresh();
                }
            });
            group.add(&times);
        }
        if !preview && !s.granted {
            group.add(&self.toggle("允许读取排行榜", message("denied"), "grant", &s.key, false));
            return;
        }
        let loading = row(
            if preview {
                "正在读取作品…"
            } else {
                "正在读取排行榜…"
            },
            "",
        );
        group.add(&loading);
        self.source_task(
            false,
            move |shelf| {
                if preview {
                    perform::<Comic>(&shelf, request).map(|comic| Ranking {
                        comics: vec![comic],
                    })
                } else {
                    perform::<Ranking>(&shelf, request)
                }
            },
            move |ui, result| {
                group.remove(&loading);
                if preview && result.is_err() {
                    // A failed request or a login retry resumes only this source.
                    ui.sources.preview.replace(Some(s.key.clone()));
                }
                match result {
                    Ok(data) if preview => {
                        let title = data
                            .comics
                            .first()
                            .map(|c| c.title.as_str())
                            .filter(|s| !s.is_empty())
                            .unwrap_or("暂无作品");
                        group.add(&ui.action(
                            title,
                            "刷新预览",
                            "view-refresh-symbolic",
                            move |ui| {
                                ui.sources.preview.replace(Some(s.key.clone()));
                                ui.refresh();
                            },
                        ));
                    }
                    Ok(data) if data.comics.is_empty() => group.add(&row("榜单暂无内容", "")),
                    Ok(data) => {
                        for (index, comic) in data.comics.iter().enumerate() {
                            let item = row(&comic.title, "");
                            item.add_prefix(&label(&format!("{:02}", index + 1), "accent"));
                            group.add(&item);
                        }
                    }
                    Err(code) if matches!(code.as_str(), "login_required" | "login_expired") => {
                        group.add(&row(
                            message(&code),
                            if preview {
                                "成功后会自动重试预览。"
                            } else {
                                "成功后会自动返回这个榜单。"
                            },
                        ));
                        ui.login_actions(&group, &s, state.persistent);
                    }
                    Err(code) if code == "denied" && !preview => group.add(&ui.toggle(
                        "允许读取排行榜",
                        message(&code),
                        "grant",
                        &s.key,
                        false,
                    )),
                    Err(code) => group.add(&ui.action(
                        "重试",
                        message(&code),
                        "view-refresh-symbolic",
                        |ui| ui.refresh(),
                    )),
                }
            },
        );
    }
}

#[test]
fn display_name_does_not_replace_period_key() {
    assert_eq!(period("month-本月-热门"), ("month", "本月-热门"));
    assert_eq!(period("day"), ("day", "day"));
}
