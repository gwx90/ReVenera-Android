//! Multi-source Home requests use the Android daily planner. Only the native
//! host knows the saved instance grant. Revalidate its exact source snapshot
//! under the shelf lock before each callback, then release the lock for I/O.
use super::{storage, text, Inner, Result, SourceCancellation, SourceShelf};
use crate::{
    daily_candidates, daily_requests, daily_sample, DailyConfig, DailyEndpoint, RuleBookKey,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::HashSet;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Origin {
    key: String,
    script_digest: String,
    logged: bool,
    #[serde(default)]
    session_id: Option<String>,
    #[serde(default)]
    channel: String,
}

impl Origin {
    fn check(&self, inner: &Inner, external: bool) -> Result<usize> {
        let index = inner.registry.lookup(&self.key, external)?;
        let item = &inner.registry.items[index];
        if !item.enabled {
            return Err("disabled");
        }
        if item.logged() != self.logged
            || item.script_digest() != self.script_digest
            || self
                .session_id
                .as_ref()
                .is_some_and(|id| id != &item.session_id)
        {
            return Err("stale");
        }
        Ok(index)
    }
}

#[derive(Deserialize)]
struct Request {
    origins: Vec<Origin>,
    tags: Vec<String>,
    day: i32,
    seed: i32,
    batch: i32,
    #[serde(default)]
    lane: String,
    #[serde(default)]
    language: String,
    #[serde(default, rename = "uiLanguage")]
    ui_language: String,
}

struct Selection<'a> {
    request: &'a Request,
    shelf: &'a SourceShelf,
    token: &'a SourceCancellation,
}

fn book_key(book: &Value) -> RuleBookKey {
    RuleBookKey {
        source_key: text(book, "key").into(),
        id: text(book, "id").into(),
    }
}

impl SourceShelf {
    pub(super) fn home_daily(&self, req: &Value) -> Result<Value> {
        let mut r: Request =
            serde_json::from_value(req.clone()).map_err(|_| "invalid_arguments")?;
        let mut keys = HashSet::new();
        if r.batch < 0
            || r.lane.len() > 220
            || r.language.len() > 64
            || !(1..=64).contains(&r.origins.len())
            || r.origins.iter().any(|o| {
                o.key.trim().is_empty()
                    || o.key == "local"
                    || !keys.insert(&o.key)
                    || o.channel.len() > 8192
            })
            || r.tags.len() > 32
            || r.tags
                .iter()
                .any(|tag| tag.trim().is_empty() || tag.len() > 4096)
        {
            return Err("invalid_arguments");
        }
        if r.lane.is_empty() {
            r.lane = storage::ticket()?;
        }
        let name = format!("@daily:{}", r.lane);
        let mut inner = self.inner.lock().map_err(|_| "storage")?;
        for origin in &mut r.origins {
            let i = origin.check(&inner, self.external)?;
            origin.session_id = Some(inner.registry.items[i].session_id.clone());
        }
        let token = inner.begin(&name);
        drop(inner);
        let result = Selection {
            request: &r,
            shelf: self,
            token: &token,
        }
        .collect();
        let inner = self.finish(&name, &token)?;
        for origin in &r.origins {
            let i = inner.registry.lookup(&origin.key, self.external)?;
            let current = &inner.registry.items[i];
            if current.enabled
                && origin.logged
                && !current.logged()
                && current.script_digest() == origin.script_digest
            {
                return Err("login_expired");
            }
            origin.check(&inner, self.external)?;
        }
        result
    }
}

impl Selection<'_> {
    fn fetch(&self, index: usize, slot: usize, mut req: Value) -> Result<Value> {
        let origin = &self.request.origins[index];
        req["key"] = json!(origin.key);
        req["uiLanguage"] = json!(self.request.ui_language);
        req["lane"] = json!(format!("daily:{}:{slot}", self.request.lane));
        let inner = self.shelf.inner.lock().map_err(|_| "storage")?;
        if self.token.is_cancelled() {
            return Err("cancelled");
        }
        let index = origin.check(&inner, self.shelf.external)?;
        self.shelf.browse(inner, index, &req, false)
    }

    fn collect(&self) -> Result<Value> {
        let r = self.request;
        let tagged = !r.tags.is_empty();
        let config = DailyConfig {
            enabled: true,
            sources: r.origins.iter().map(|o| o.key.clone()).collect(),
            tags: r.tags.iter().map(|s| s.trim().to_owned()).collect(),
            pages: vec![],
            search: None,
            language: r.language.clone(),
            filter: String::new(),
            day: r.day,
            seed: r.seed,
        };
        let mut endpoints = vec![];
        let wanted: HashSet<_> = config
            .tags
            .iter()
            .map(|tag| crate::rules::folded(tag))
            .collect();
        let mut category_ids = vec![];
        let mut failure = None;
        for (i, origin) in r.origins.iter().enumerate() {
            let kind = if tagged { "category" } else { "discover" };
            let menu = self.fetch(i, 0, json!({"op":"browseInfo","kind":kind}));
            // A dynamic category listing may be offline while search still works.
            let menu = match menu {
                Err("source_error" | "network" | "offline" | "timeout") if tagged => {
                    self.fetch(i, 0, json!({"op":"browseInfo","kind":"search"}))
                }
                other => other,
            };
            let menu = match menu {
                Ok(value) => value,
                Err(code @ ("cancelled" | "stale" | "disabled" | "no_source")) => return Err(code),
                Err(code) => {
                    failure.get_or_insert(code);
                    Value::Null
                }
            };
            let mut endpoint = DailyEndpoint {
                key: origin.key.clone(),
                channels: vec![],
                titles: vec![],
                categories: vec![],
                searchable: menu["search"] == true,
            };
            let mut ids = vec![];
            if tagged {
                // Do not retain every source's filters or up to 1,024 category
                // payloads per source. The planner only uses the first match.
                let mut matched = HashSet::new();
                for option in menu["categories"].as_array().into_iter().flatten() {
                    for title in ["rawTitle", "title"].map(|field| text(option, field)) {
                        let key = crate::rules::folded(title.trim());
                        if wanted.contains(&key) && matched.insert(key) {
                            endpoint.categories.push(title.to_owned());
                            ids.push(text(option, "id").to_owned());
                        }
                    }
                }
            } else {
                let choices = menu["discover"].as_array().into_iter().flatten();
                for choice in choices {
                    let id = text(choice, "id");
                    if origin.channel.is_empty() || origin.channel == id {
                        endpoint
                            .channels
                            .push(id.parse().map_err(|_| "source_error")?);
                        endpoint.titles.push(text(choice, "title").into());
                        break;
                    }
                }
                if !menu.is_null() && !origin.channel.is_empty() && endpoint.channels.is_empty() {
                    return Err("missing_channel");
                }
            }
            endpoints.push(endpoint);
            category_ids.push(ids);
        }

        let jobs = daily_requests(endpoints.clone(), config.clone(), r.batch);
        let mut chosen: Vec<Value> = vec![];
        let mut succeeded = false;
        for wave in jobs.chunks(3) {
            // Keep the plan order even if the source callbacks finish out of order.
            let results = std::thread::scope(|scope| {
                let mut threads = vec![];
                for (slot, job) in wave.iter().enumerate() {
                    let index = job.source as usize;
                    let (kind, channel, keyword) = if let Some(page) = job.explore {
                        (
                            "discover",
                            endpoints[index].channels[page as usize].to_string(),
                            "",
                        )
                    } else if let Some(category) = job.category {
                        (
                            "category",
                            category_ids[index][category as usize].clone(),
                            "",
                        )
                    } else {
                        (
                            "search",
                            String::new(),
                            config.tags[job.tag.unwrap() as usize].as_str(),
                        )
                    };
                    let req = json!({"op":"feed","kind":kind,"channel":channel,"keyword":keyword,
                        "language":config.language,"page":1});
                    threads.push(scope.spawn(move || self.fetch(index, slot, req)));
                }
                threads
                    .into_iter()
                    .map(|t| t.join().unwrap_or(Err("source_error")))
                    .collect::<Vec<_>>()
            });
            let mut rows = vec![];
            for result in results {
                match result {
                    Ok(page) => {
                        succeeded = true;
                        let comics = page["comics"].as_array().ok_or("source_error")?;
                        for i in daily_sample(comics.len() as i32, r.day, r.seed, r.batch) {
                            rows.push(comics[i as usize].clone());
                        }
                    }
                    Err(code @ ("cancelled" | "stale" | "disabled" | "no_source")) => {
                        return Err(code)
                    }
                    Err(code) => {
                        failure.get_or_insert(code);
                    }
                }
            }
            let mut added = daily_candidates(
                rows.iter().map(book_key).collect(),
                chosen.iter().map(book_key).collect(),
                config.sources.clone(),
                r.day ^ r.seed ^ r.batch,
            );
            added.sort_unstable();
            chosen.extend(added.into_iter().map(|i| rows[i as usize].take()));
            if chosen.len() == 24 {
                break;
            }
        }
        if !succeeded {
            return Err(failure.unwrap_or("unsupported"));
        }
        Ok(json!({"comics":chosen,"more":false,"cursor":""}))
    }
}
