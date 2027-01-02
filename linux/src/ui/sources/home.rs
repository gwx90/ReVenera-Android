//! Built-in, opt-in Discover and ranking providers. The saved module owns
//! its grant. Results and opaque image handles live only in this Home view.
use super::*;
use crate::{browse::HomeFeed, modules::DAILY, ui::books::HomeItem};
use revenera_core::{home_online, HomeSelection, ModuleAccess, RuleBookKey, RuleComic};

fn key(book: &Book) -> RuleBookKey {
    RuleBookKey {
        source_key: book.key.clone(),
        id: book.id.clone(),
    }
}

impl Ui {
    fn online_picks(&self, books: &[Rc<Book>], access: &ModuleAccess, limit: u8) -> HomeSelection {
        let library = self.library.borrow();
        let blocked = library
            .state
            .profile
            .blocked
            .split([',', '，', '\n'])
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
            .collect();
        let read = books
            .iter()
            .filter(|b| library.state.online.resume(&b.work()).is_some())
            .map(|b| key(b))
            .collect();
        let downloaded = self
            .snapshot()
            .into_iter()
            .flat_map(|s| {
                s.downloads
                    .iter()
                    .filter(|job| job.readable() && job.book.key == access.scope)
                    .map(|job| key(&job.book))
                    .collect::<Vec<_>>()
            })
            .collect();
        let candidates = books
            .iter()
            .map(|b| RuleComic {
                key: key(b),
                title: b.title.clone(),
                subtitle: b.subtitle.clone(),
                description: String::new(),
                tags: b.tags.clone(),
            })
            .collect();
        let (day, batch) = self.daily_offset();
        home_online(
            candidates,
            vec![access.scope.clone()],
            blocked,
            read,
            downloaded,
            access.instance != DAILY,
            day,
            0,
            limit.into(),
            batch,
        )
    }

    pub(in crate::ui) fn online_suggestions(
        self: &Rc<Self>,
        body: &gtk::Box,
        heading: &gtk::Box,
        access: ModuleAccess,
        period: &str,
        limit: u8,
    ) {
        let ranking = access.instance != DAILY;
        let (day, _) = self.daily_offset();
        let view = self.view_state();
        let mut state = view.borrow_mut();
        let saved = state.home.entry(access.instance.clone());
        let new_feed = || HomeFeed {
            access: access.clone(),
            day,
            channels: Vec::new(),
            feed: Feed {
                channel: if ranking {
                    period.into()
                } else {
                    String::new()
                },
                ..Default::default()
            },
        };
        let entry = saved.or_insert_with(new_feed);
        if entry.access != access || entry.day != day {
            *entry = new_feed();
        }
        let feed = &mut entry.feed;
        let more = feed.more;
        let error = feed.error.clone();
        let loading = (feed.page == 0 && error.is_none()) || feed.request_next;
        feed.request_next = false;
        let books = feed.books.clone();
        let kind = if ranking { Kind::Rank } else { Kind::Discover };
        let discover = (!ranking && feed.channel.is_empty()).then(|| period.to_owned());
        let request = feed.request(&access.scope, kind, "");
        drop(state);

        if !loading {
            let refresh = icon_button(
                "view-refresh-symbolic",
                if error.is_some() {
                    tr("重试")
                } else if ranking {
                    tr("刷新排行榜")
                } else {
                    tr("刷新每日推荐")
                },
            );
            refresh.connect_clicked(glib::clone!(
                #[weak(rename_to=ui)]
                self,
                #[weak]
                body,
                #[strong]
                access,
                move |button| {
                    if button.root().is_none() || !ui.home_permits(&access, "refresh") {
                        return;
                    }
                    ui.view_state().borrow_mut().home.remove(&access.instance);
                    if !ranking {
                        ui.daily_batch.set(None);
                    }
                    ui.suggestions(&body, &access.instance, ui.sources.state().as_ref());
                }
            ));
            heading.append(&refresh);
        }
        if let Some(code) = &error {
            body.append(&label(message(code), "dim-label"));
            if matches!(code.as_str(), "login_required" | "login_expired") {
                self.link(body, Section::Sources);
            }
        }
        if !books.is_empty() || (!loading && error.is_none()) {
            let picks = self.online_picks(&books, &access, limit);
            let cards = picks
                .indices
                .into_iter()
                .map(|i| HomeItem::Online(books[i as usize].clone()))
                .collect();
            self.module_cards(
                body,
                heading,
                access.clone(),
                cards,
                !ranking && picks.total > limit.into(),
            );
            if more && !loading && error.is_none() && (picks.total < limit.into() || !ranking) {
                let next = gtk::Button::builder()
                    .child(&label(tr("加载更多"), ""))
                    .halign(gtk::Align::Center)
                    .css_classes(["pill"])
                    .build();
                let title = crate::modules::title(&access.instance, true);
                name(
                    &next,
                    &tr_format!(
                        "加载更多 · {title}",
                        "載入更多 · {title}",
                        "Load More · {title}"
                    ),
                );
                next.connect_clicked(glib::clone!(
                    #[weak(rename_to=ui)]
                    self,
                    #[strong]
                    access,
                    #[weak]
                    body,
                    move |button| {
                        if button.root().is_none() || !ui.home_permits(&access, "refresh") {
                            return;
                        }
                        if let Some(saved) =
                            ui.view_state().borrow_mut().home.get_mut(&access.instance)
                        {
                            saved.feed.request_next = true;
                        }
                        ui.suggestions(&body, &access.instance, ui.sources.state().as_ref());
                    }
                ));
                body.append(&next);
            }
        }
        if loading {
            self.request_home(body, access, discover, request);
        }
    }

    fn request_home(
        self: &Rc<Self>,
        body: &gtk::Box,
        access: ModuleAccess,
        discover: Option<String>,
        request: Value,
    ) {
        let ranking = access.instance != DAILY;
        body.append(&label(tr("正在加载…"), "dim-label"));
        let body = body.clone();
        if let Some(selected) = discover {
            if !self.home_permits(&access, "read") {
                return;
            }
            self.request(
                json!({"op":"browseInfo","key":access.scope,"kind":"discover","channel":""}),
                move |ui, result: Result<Info, String>| {
                    if !ui.home_permits(&access, "read") {
                        return;
                    }
                    if let Some(saved) = ui.view_state().borrow_mut().home.get_mut(&access.instance)
                    {
                        let channel = result.and_then(|info| {
                            saved.channels = info.discover;
                            // A vanished selection must not silently grant a different channel.
                            saved
                                .channels
                                .iter()
                                .find(|c| selected.is_empty() || c.id == selected)
                                .map(|c| c.id.clone())
                                .filter(|id| !id.is_empty())
                                .ok_or("unsupported".into())
                        });
                        match channel {
                            Ok(channel) => saved.feed.channel = channel,
                            Err(err) => saved.feed.error = Some(err),
                        }
                    }
                    ui.suggestions(&body, &access.instance, ui.sources.state().as_ref());
                },
            );
        } else if self.home_permits(&access, if ranking { "query-ranking" } else { "read" }) {
            self.request(request, move |ui, result| {
                if !ui.home_permits(&access, "read") {
                    // The shelf can expire a session while resolving this request.
                    ui.view_state().borrow_mut().home.remove(&access.instance);
                    if body.root().is_some() {
                        while let Some(child) = body.first_child() {
                            body.remove(&child);
                        }
                        body.append(&label(message("stale"), "dim-label"));
                    }
                    return;
                }
                if let Some(saved) = ui.view_state().borrow_mut().home.get_mut(&access.instance) {
                    saved.feed.accept(&access.scope, result);
                }
                ui.suggestions(&body, &access.instance, ui.sources.state().as_ref());
            });
        }
    }
}
