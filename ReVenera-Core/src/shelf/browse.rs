// F5 read-only browsing. A view may supersede its own request by reusing
// a lane. Independent windows, aggregate searches and cover loads coexist.
use super::{media, storage, text, Inner, Item, Result, SourceCancellation, SourceShelf, Value};
use crate::{search_has_more, search_keyword, search_selection};
use serde_json::json;
use std::collections::HashSet;
use std::sync::{Arc, MutexGuard};

type Invoke<'a> = dyn Fn(&str, Value) -> Result<Value> + 'a;

fn scalar(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn update_time(info: &Value) -> String {
    let stamp = scalar(&info["updateTime"]);
    if super::personal::calendar(&stamp).is_some() || stamp.parse::<u64>().is_ok() {
        return stamp;
    }
    info["tags"]
        .as_object()
        .into_iter()
        .flatten()
        .find_map(|(name, values)| {
            if !matches!(
                name.to_ascii_lowercase().as_str(),
                "更新"
                    | "更新时间"
                    | "更新時間"
                    | "最后更新"
                    | "最後更新"
                    | "update"
                    | "last update"
            ) {
                return None;
            }
            let first = values.as_str().or_else(|| values[0].as_str())?;
            super::personal::calendar(first).map(|_| first.to_owned())
        })
        .unwrap_or_default()
}

fn strings(v: &Value) -> Vec<String> {
    v.as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
        .filter(|s| !s.trim().is_empty() && s.len() <= 1024)
        .take(256)
        .map(String::from)
        .collect()
}

fn tags(v: &Value) -> Vec<String> {
    let mut result = if let Some(groups) = v.as_object() {
        groups.values().flat_map(strings).take(256).collect()
    } else {
        strings(v)
    };
    let mut seen = HashSet::new();
    result.retain(|tag| seen.insert(tag.clone()));
    result
}

fn field<'a>(req: &'a Value, name: &str) -> Result<&'a str> {
    let value = text(req, name);
    if value.trim().is_empty() || value.len() > 8192 {
        Err("invalid_arguments")
    } else {
        Ok(value)
    }
}

fn options(groups: &Value, input: &Value) -> Result<Vec<String>> {
    let groups = groups.as_array().ok_or("source_error")?;
    let initial = if input.is_null() {
        vec![]
    } else {
        serde_json::from_value::<Vec<String>>(input.clone()).map_err(|_| "invalid_arguments")?
    };
    if initial.len() > 32
        || initial.iter().any(|s| s.len() > 4096)
        || (!groups.is_empty() && initial.len() > groups.len())
    {
        return Err("invalid_arguments");
    }
    let defaults = groups.iter().map(|g| text(g, "value").to_owned()).collect();
    let selected = search_selection(defaults, initial);
    for (group, value) in groups.iter().zip(&selected) {
        if !group["options"]
            .as_array()
            .is_some_and(|a| a.iter().any(|o| text(o, "id") == value))
        {
            return Err("invalid_arguments");
        }
    }
    Ok(selected)
}

struct Browser<'a> {
    key: &'a str,
    capabilities: &'a Value,
    invoke: &'a Invoke<'a>,
    media: &'a mut media::Batch,
}

impl Browser<'_> {
    fn book(&mut self, row: &Value, id: &str) -> Result<Value> {
        let title = scalar(&row["title"]);
        let subtitle = if row["subtitle"].is_null() {
            scalar(&row["subTitle"])
        } else {
            scalar(&row["subtitle"])
        };
        let cover = self.media.add(self.key, id, None, text(row, "cover"))?;
        let mut book = json!({"key":self.key,"id":id,"title":if title.is_empty(){id}else{&title},
            "subtitle":subtitle,"tags":tags(&row["tags"]),"cover":cover,"details":self.capabilities["info"]==true});
        if !row["favoriteId"].is_null() {
            book["favoriteId"] = json!(scalar(&row["favoriteId"]));
        }
        Ok(book)
    }

    fn books(&mut self, rows: &Value) -> Result<Vec<Value>> {
        let mut ids = HashSet::new();
        let mut result = vec![];
        for row in rows.as_array().into_iter().flatten().take(500) {
            let id = scalar(&row["id"]);
            if !id.trim().is_empty() && ids.insert(id.clone()) {
                result.push(self.book(row, &id)?);
            }
        }
        Ok(result)
    }

    fn feed(&mut self, req: &Value) -> Result<Value> {
        let kind = text(req, "kind");
        let channel = text(req, "channel");
        let cursor = text(req, "cursor");
        let page = match req.get("page") {
            Some(v) => v
                .as_i64()
                .filter(|p| (1..=i32::MAX as i64).contains(p))
                .ok_or("invalid_arguments")? as i32,
            None => 1,
        };
        if channel.len() > 8192
            || cursor.len() > 16384
            || (page == 1 && !cursor.is_empty())
            || text(req, "keyword").len() > 4096
        {
            return Err("invalid_arguments");
        }
        let lang = match text(req, "language") {
            "zh" => "chinese",
            "en" => "english",
            "ja" => "japanese",
            other => other,
        };
        let keyword = search_keyword(self.key.into(), text(req, "keyword").into(), lang.into());
        let selected = match kind {
            "search" | "category" => {
                let menu = (self.invoke)(
                    "#menu",
                    json!([kind, if kind == "category" { channel } else { "" }]),
                )?;
                let name = if kind == "search" {
                    "filters"
                } else {
                    "categoryFilters"
                };
                options(&menu[name], &req["options"])?
            }
            "discover" | "rank" => vec![],
            _ => return Err("unsupported"),
        };
        let next = (!cursor.is_empty()).then_some(cursor);
        let result = (self.invoke)(
            "#feed",
            json!([kind, channel, keyword, selected, page, next]),
        )?;
        if !result["comics"].is_array() {
            return Err("source_error");
        }
        let cursor_paged = result["cursorPaged"] == true;
        if (cursor_paged && page > 1 && cursor.trim().is_empty())
            || (!cursor_paged && !cursor.is_empty())
        {
            return Err("invalid_arguments");
        }
        let comics = self.books(&result["comics"])?;
        let next = scalar(&result["next"]);
        let next =
            if cursor_paged && !next.trim().is_empty() && next != cursor && next.len() <= 16384 {
                Some(next)
            } else {
                None
            };
        let last = scalar(&result["maxPage"]).parse::<i32>().ok();
        let more = search_has_more(cursor_paged, next.clone(), page, last, !comics.is_empty());
        Ok(json!({"comics":comics,"more":more,"cursor":next.unwrap_or_default()}))
    }

    fn remote(&mut self, req: &Value) -> Result<Value> {
        let op = text(req, "op");
        if self.capabilities["remote"] != true {
            return Err("unsupported");
        }
        if op == "remoteFavorite" {
            field(req, "id")?;
        }
        if op == "remoteCreate" {
            field(req, "name")?;
        }
        let page = req
            .get("page")
            .map_or(Some(1), Value::as_i64)
            .filter(|v| (1..=i32::MAX as i64).contains(v))
            .ok_or("invalid_arguments")?;
        let cursor = text(req, "cursor");
        if cursor.len() > 16384 || (page == 1 && !cursor.is_empty()) {
            return Err("invalid_arguments");
        }
        let result = (self.invoke)(
            "#remote",
            json!([
                op,
                text(req, "id"),
                text(req, "folder"),
                req["enabled"],
                page,
                cursor,
                text(req, "favoriteId"),
                text(req, "name").trim()
            ]),
        )?;
        if op != "remoteList" {
            return Ok(result);
        }
        if !result["comics"].is_array() {
            return Err("source_error");
        }
        let comics = self.books(&result["comics"])?;
        let by_cursor = result["cursorPaged"] == true;
        let next = scalar(&result["next"]);
        let next = if by_cursor && next != cursor && next.len() <= 16384 {
            next
        } else {
            String::new()
        };
        let more = !comics.is_empty()
            && if by_cursor {
                !next.trim().is_empty()
            } else {
                page < scalar(&result["maxPage"]).parse().unwrap_or(1)
            };
        Ok(
            json!({"comics":comics,"more":more,"cursor":next,"cursorPaged":by_cursor,
            "oldestFirst":result["oldestFirst"],"maxPage":scalar(&result["maxPage"]).parse::<u64>().unwrap_or(1)}),
        )
    }

    fn detail(&mut self, req: &Value) -> Result<Value> {
        let id = field(req, "id")?;
        let info = (self.invoke)("#detail", json!([id]))?;
        let book = self.book(&info, id)?;
        if req["checkOnly"] == true {
            return Ok(json!({"chapters":info["chapters"],"updateTime":update_time(&info)}));
        }
        let author = ["author", "authors", "uploader"]
            .iter()
            .map(|name| &info[name])
            .chain(
                ["作者", "author", "artist"]
                    .iter()
                    .map(|name| &info["tags"][name]),
            )
            .map(|v| {
                if v.is_array() {
                    strings(v).join("、")
                } else {
                    scalar(v)
                }
            })
            .find(|s| !s.is_empty())
            .unwrap_or_default();
        let mut thumbnails = info["thumbnails"].clone();
        if thumbnails.is_null() && self.capabilities["thumbnails"] == true {
            if let Ok(page) = (self.invoke)("comic.loadThumbnails", json!([id, null])) {
                thumbnails = page["thumbnails"].clone();
            }
        }
        let thumbs = thumbnails
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
            .filter(|v| !v.is_empty())
            .take(60)
            .map(|v| self.media.add(self.key, id, None, v))
            .collect::<Result<Vec<_>>>()?;
        let mut comments = info["comments"].clone();
        if comments.is_null() && self.capabilities["comments"] == true {
            if let Ok(page) =
                (self.invoke)("comic.loadComments", json!([id, info["subId"], 1, null]))
            {
                comments = page["comments"].clone();
            }
        }
        let comments: Vec<_> = comments
            .as_array()
            .into_iter()
            .flatten()
            .take(100)
            .filter_map(|c| {
                let content = c.as_str().unwrap_or_else(|| text(c, "content"));
                if content.is_empty() {
                    return None;
                }
                let user = text(c, "userName");
                Some(if user.is_empty() {
                    content.to_owned()
                } else {
                    format!("{user} · {content}")
                })
            })
            .collect();
        let rating = if info["stars"].is_null() {
            scalar(&info["rating"])
        } else {
            scalar(&info["stars"])
        };
        let related = self.books(&info["recommend"])?;
        let chapters = info["chapters"].as_array().ok_or("source_error")?;
        if chapters.len() > 65536 {
            return Err("limit");
        }
        Ok(
            json!({"book":book,"author":author,"description":text(&info,"description"),"rating":rating,
            "remote":self.capabilities["remote"],"updateTime":update_time(&info),"chapters":chapters,"related":related,"thumbnails":thumbs,"comments":comments}),
        )
    }

    fn pages(&mut self, req: &Value) -> Result<Value> {
        let id = field(req, "id")?;
        let chapter = text(req, "chapter");
        if chapter.len() > 8192 {
            return Err("invalid_arguments");
        }
        let result = (self.invoke)(
            "comic.loadEp",
            json!([id, (!chapter.is_empty()).then_some(chapter)]),
        )?;
        let mut images = vec![];
        for page in result["images"].as_array().ok_or("source_error")? {
            // Never collapse a missing page and shift a saved reading position.
            let url = page
                .as_str()
                .filter(|v| !v.trim().is_empty())
                .ok_or("source_error")?;
            images.push(self.media.add(self.key, id, Some(chapter), url)?);
        }
        if images.is_empty() {
            return Err("source_error");
        }
        Ok(json!({"images":images}))
    }
}

impl SourceShelf {
    pub(super) fn browse(
        &self,
        mut inner: MutexGuard<'_, Inner>,
        index: usize,
        req: &Value,
        background: bool,
    ) -> Result<Value> {
        let item = &inner.registry.items[index];
        let op = text(req, "op");
        if op == "feed" && text(req, "kind") == "rank" {
            if !item.granted {
                return Err("denied");
            }
            if !item
                .ranking
                .iter()
                .any(|r| r.split('-').next() == Some(text(req, "channel")))
            {
                return Err("no_ranking");
            }
        }
        let asset = if op == "image" {
            let ticket = field(req, "url")?;
            let asset = inner.media.get(&item.key, ticket)?;
            if let Some(value) = inner.media.cached(ticket) {
                return Ok(value);
            }
            Some(asset)
        } else {
            None
        };
        let lane = text(req, "lane");
        if lane.len() > 256 {
            return Err("invalid_arguments");
        }
        let lane = if lane.is_empty() {
            storage::ticket()?
        } else {
            lane.to_owned()
        };
        let scope = if background { "work" } else { "read" };
        let job = format!("@{scope}:{}:{}", item.key, lane);
        let item = item.clone();
        let token = inner.begin(&job);
        drop(inner);
        let mut batch = media::Batch::default();
        let result = self.load(&item, req, asset, token.clone(), &mut batch);
        let mut inner = self.finish(&job, &token)?;
        let index = inner.registry.lookup(&item.key, self.external)?;
        let current = &inner.registry.items[index];
        if !current.enabled || current.logged() != item.logged() {
            return Err("stale");
        }
        if matches!(result, Err("login_expired")) && current.session == item.session {
            let mut registry = inner.registry.clone();
            let entry = &mut registry.items[index];
            entry.session.reset();
            self.vault.seal(entry)?;
            inner.cancel(&item.key);
            inner.media.revoke(&item.key);
            self.save(&mut inner, registry)?;
        }
        let (data, session) = result?;
        // Simultaneous readers may set cookies. A late snapshot can never
        // replace a more recent session or bring back a logged-out account.
        if let Some(session) = session {
            if session != item.session && inner.registry.items[index].session == item.session {
                let mut registry = inner.registry.clone();
                let entry = &mut registry.items[index];
                entry.session = session;
                self.vault.seal(entry)?;
                self.save(&mut inner, registry)?;
            }
        }
        inner.media.publish(batch);
        if op == "image" {
            inner.media.cache(text(req, "url"), &data);
        }
        Ok(data)
    }

    fn load(
        &self,
        item: &Item,
        req: &Value,
        asset: Option<media::Media>,
        token: Arc<SourceCancellation>,
        batch: &mut media::Batch,
    ) -> Result<(Value, Option<super::Session>)> {
        let op = text(req, "op");
        if item.builtin == "komga" && op != "browseInfo" && !item.logged() {
            return Err("login_required");
        }
        let (vm, transport) = self.mount(item, token.clone())?;
        let classify = |error| match error {
            "login_required" if item.logged() => "login_expired",
            other => other,
        };
        let invoke = |name: &str, args: Value| -> Result<Value> {
            let encoded = vm
                .send(name, args, token.clone())
                .map_err(|e| classify(transport.error(e)))?;
            serde_json::from_str(&encoded).map_err(|_| "source_error")
        };
        if let Some(media) = asset {
            let config = invoke("#media", media.arguments())?;
            return Ok((transport.image(&config, &token).map_err(classify)?, None));
        }
        let meta: Value = serde_json::from_str(&vm.metadata()).map_err(|_| "invalid_source")?;
        let mut browser = Browser {
            key: &item.key,
            capabilities: &meta["capabilities"],
            invoke: &invoke,
            media: batch,
        };
        let response = match op {
            "browseInfo" => {
                // Some sources load categories over the network. Only the
                // category picker needs the list. Opening a saved category
                // needs its filters, even if the listing itself is offline.
                let channel = text(req, "channel");
                let scope = match text(req, "kind") {
                    "search" | "discover" | "detail" => "basic",
                    _ if !channel.is_empty() => "category",
                    _ => "menu",
                };
                let mut menu = invoke("#menu", json!([scope, channel]))?;
                menu["remote"] = browser.capabilities["remote"].clone();
                menu
            }
            "remoteList" | "remoteFolders" | "remoteCreate" | "remoteDelete" | "remoteFavorite" => {
                browser.remote(req)?
            }
            "suggest" => {
                let result = invoke("search.suggest", json!([text(req, "keyword")]))?;
                json!({"tags":tags(&result)})
            }
            "feed" => browser.feed(req)?,
            "detail" => browser.detail(req)?,
            "pages" => browser.pages(req)?,
            _ => return Err("unsupported"),
        };
        let session = super::Session {
            data: invoke("#snapshot", json!([]))?,
            cookies: transport.snapshot()?,
            preferences: item.session.preferences.clone(),
        };
        Ok((response, Some(session)))
    }
}
