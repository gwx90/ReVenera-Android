//! Built-in, opt-in Discover and ranking providers. The saved module owns
//! its grant. Results and opaque image handles live only in this Home view.
use super::*;
use crate::{
    browse::HomeFeed,
    modules::{Online, DAILY},
    ui::books::HomeItem,
};
use revenera_core::{daily_refresh, HomeSelection, ModuleAccess, RuleBookKey, RuleComic};

fn key(book: &Book) -> RuleBookKey {
    RuleBookKey {
        source_key: book.key.clone(),
        id: book.id.clone(),
    }
}

impl Ui {
    fn online_picks(
        &self,
        books: &[Rc<Book>],
        allowed: Vec<String>,
        access: &ModuleAccess,
        limit: u8,
    ) -> HomeSelection {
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
                    .filter(|job| job.readable() && allowed.contains(&job.book.key))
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
        let previous = self
            .daily_batch
            .borrow()
            .as_ref()
            .map_or_else(Vec::new, |saved| saved.previous(day, access));
        daily_refresh(
            candidates,
            allowed,
            blocked,
            read,
            downloaded,
            access.instance != DAILY,
            day,
            0,
            limit.into(),
            batch,
            previous,
        )
    }

    pub(in crate::ui) fn online_suggestions(
        self: &Rc<Self>,
        body: &gtk::Box,
        heading: &gtk::Box,
        access: ModuleAccess,
        online: &Online,
        origins: &[&Source],
        limit: u8,
    ) {
        let ranking = access.instance != DAILY;
        let (day, batch) = self.daily_offset();
        let mixed = !ranking && online.mixed();
        let fetch_batch = if mixed { batch } else { 0 };
        let view = self.view_state();
        let mut state = view.borrow_mut();
        let saved = state.home.entry(access.instance.clone());
        let new_feed = || HomeFeed {
            access: access.clone(),
            day,
            batch: fetch_batch,
            keys: origins.iter().map(|s| s.key.clone()).collect(),
            channels: Vec::new(),
            feed: Feed {
                channel: if ranking {
                    online.period.clone()
                } else {
                    String::new()
                },
                ..Default::default()
            },
        };
        let entry = saved.or_insert_with(new_feed);
        if entry.access != access || entry.day != day || entry.batch != fetch_batch {
            *entry = new_feed();
        }
        let feed = &mut entry.feed;
        let more = feed.more;
        let error = feed.error.clone();
        let loading = (feed.page == 0 && error.is_none()) || feed.request_next;
        feed.request_next = false;
        let books = feed.books.clone();
        let kind = if ranking { Kind::Rank } else { Kind::Discover };
        let discover =
            (!ranking && !mixed && feed.channel.is_empty()).then(|| online.period.clone());
        let request = loading.then(|| {
            if mixed {
                // The application has one window and one daily instance.
                let origins: Vec<_> = origins.iter().enumerate().map(|(i, source)| json!({
                    "key":source.key, "scriptDigest":source.script_digest, "logged":source.logged,
                    "channel":if i == 0 {online.period.as_str()} else {""}
                })).collect();
                json!({"op":"homeDaily","lane":access.instance,"origins":origins,
                    "tags":online.tags,"day":day,"seed":0,"batch":batch})
            } else {
                feed.request(&access.scope, &online.digest, kind, "")
            }
        });
        let allowed = entry.keys.clone();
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
                        ui.daily_batch.take();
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
            let picks = self.online_picks(&books, allowed, &access, limit);
            let cards = picks
                .indices
                .into_iter()
                .map(|i| {
                    let book = books[i as usize].clone();
                    let name = origins
                        .iter()
                        .find(|s| origins.len() > 1 && s.key == book.key)
                        .map(|s| s.name.clone());
                    HomeItem::Online(book, name)
                })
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
        if let Some(request) = request {
            let accounts = origins
                .iter()
                .filter(|s| s.logged)
                .map(|s| (s.key.clone(), s.script_digest.clone()))
                .collect();
            self.request_home(body, access, discover, request, accounts);
        }
    }

    // An expired account is a new module revision. Drop every stale card
    // before offering sign-in for the specific origin that lost its session.
    fn accept_home_response<T>(
        self: &Rc<Self>,
        body: &gtk::Box,
        access: &ModuleAccess,
        accounts: &[(String, String)],
        result: &Result<T, String>,
    ) -> bool {
        if self.home_permits(access, "read") {
            return true;
        }
        self.view_state().borrow_mut().home.remove(&access.instance);
        if body.root().is_none() || self.privacy.hidden() {
            return false;
        }
        while let Some(child) = body.first_child() {
            body.remove(&child);
        }
        if matches!(result, Err(code) if code == "login_expired") {
            if let Some(state) = self.sources.state() {
                for source in &state.items {
                    if source.enabled
                        && !source.logged
                        && accounts.iter().any(|(key, digest)| {
                            source.key == *key && source.script_digest == *digest
                        })
                    {
                        let account = group(body, &glib::markup_escape_text(&source.name));
                        self.browse_error(&account, source, "login_expired");
                    }
                }
            }
        }
        if body.first_child().is_none() {
            body.append(&label(message("stale"), "dim-label"));
        }
        false
    }

    fn request_home(
        self: &Rc<Self>,
        body: &gtk::Box,
        access: ModuleAccess,
        discover: Option<String>,
        request: Value,
        accounts: Vec<(String, String)>,
    ) {
        let ranking = access.instance != DAILY;
        body.append(&label(tr("正在加载…"), "dim-label"));
        let body = body.clone();
        if let Some(selected) = discover {
            if !self.home_permits(&access, "read") {
                return;
            }
            self.request(
                json!({"op":"browseInfo","key":access.scope,"scriptDigest":request["scriptDigest"],"kind":"discover","channel":""}),
                move |ui, result: Result<Info, String>| {
                    if !ui.accept_home_response(&body, &access, &accounts, &result) {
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
                if !ui.accept_home_response(&body, &access, &accounts, &result) {
                    return;
                }
                if let Some(saved) = ui.view_state().borrow_mut().home.get_mut(&access.instance) {
                    saved
                        .feed
                        .accept_from(|key| saved.keys.iter().any(|k| k == key), result);
                }
                ui.suggestions(&body, &access.instance, ui.sources.state().as_ref());
            });
        }
    }
}
