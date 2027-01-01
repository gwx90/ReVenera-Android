use super::*;

pub(super) fn period(value: &str) -> (&str, &str) {
    value.split_once('-').unwrap_or((value, value))
}

impl Ui {
    pub(in crate::ui) fn discover_sources(self: &Rc<Self>, body: &gtk::Box, categories: bool) {
        let Some(state) = self.source_state(body) else {
            return;
        };
        let header = group(
            body,
            if categories {
                tr("在线分类")
            } else {
                tr("漫画源")
            },
        );
        let manage = icon_button("preferences-system-symbolic", tr("管理漫画源"));
        let weak = Rc::downgrade(self);
        manage.connect_clicked(move |_| {
            if let Some(ui) = weak.upgrade() {
                ui.select(Section::Sources)
            }
        });
        header.set_header_suffix(Some(&manage));
        let enabled: Vec<_> = state.items.iter().filter(|s| s.enabled).collect();
        let Some(index) = enabled.iter().position(|s| s.key == state.selected) else {
            let (title, code) = if state.items.is_empty() {
                (tr("添加漫画源"), "no_source")
            } else {
                (tr("选择漫画源"), "disabled")
            };
            header.add(
                &self.action(title, message(code), "network-server-symbolic", |ui| {
                    ui.select(Section::Sources)
                }),
            );
            return;
        };
        let source = enabled[index].clone();
        let selector = adw::ComboRow::builder()
            .title(tr("当前漫画源"))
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
        header.add(&selector);
        if categories {
            self.with_info(body, &source, "", move |ui, slot, s, info| {
                if info.categories.is_empty() {
                    group(slot, tr("分类")).add(&row(tr("此漫画源没有提供分类"), ""));
                    return;
                }
                ui.feed_section(slot, s, info, Kind::Category, "");
            });
            return;
        }
        self.with_info(body, &source, "", move |ui, slot, s, info| {
            let rank_first = ui.library.borrow().state.profile.ranking_first;
            if rank_first && !s.ranking.is_empty() {
                ui.feed_section(slot, s, info, Kind::Rank, "");
            }
            if !info.discover.is_empty() {
                ui.feed_section(slot, s, info, Kind::Discover, "");
            }
            if !s.ranking.is_empty() {
                if !rank_first {
                    ui.feed_section(slot, s, info, Kind::Rank, "");
                }
                return;
            }
            group(slot, tr("排行榜"))
                .add(&row(message("no_ranking"), tr("可以切换到其他漫画源。")));
            if s.search && info.discover.is_empty() {
                ui.preview_source(slot, s);
            }
        });
    }

    fn preview_source(self: &Rc<Self>, body: &gtk::Box, s: &Source) {
        let group = group(
            body,
            if s.builtin == "xkcd" {
                tr("最新一期")
            } else {
                tr("作品预览")
            },
        );
        let key = s.key.clone();
        if self.view_state().borrow_mut().preview.take().as_ref() != Some(&key) {
            group.add(&self.action(
                tr("查看作品"),
                tr("从当前漫画源请求一本漫画"),
                "view-reveal-symbolic",
                move |ui| {
                    ui.view_state().borrow_mut().preview = Some(key.clone());
                    ui.refresh();
                },
            ));
            return;
        }
        let source = s.clone();
        let loading = row(tr("正在读取作品…"), "");
        group.add(&loading);
        self.request(
            json!({"op":"probe","key":key}),
            move |ui, result: Result<Comic, String>| {
                group.remove(&loading);
                match result {
                    Ok(book) => group.add(&ui.action(
                        if book.title.is_empty() {
                            tr("暂无作品")
                        } else {
                            &book.title
                        },
                        tr("刷新预览"),
                        "view-refresh-symbolic",
                        move |ui| {
                            ui.view_state().borrow_mut().preview = Some(key.clone());
                            ui.refresh();
                        },
                    )),
                    Err(code) => {
                        ui.view_state().borrow_mut().preview = Some(key);
                        ui.browse_error(&group, &source, &code);
                    }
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
