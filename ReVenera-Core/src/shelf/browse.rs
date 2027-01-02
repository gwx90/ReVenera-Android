// F5 read-only browsing. A view may supersede its own request by reusing
// a lane. Independent windows, aggregate searches and cover loads coexist.
use super::{
    labels, media, storage, text, Inner, Item, Result, SourceCancellation, SourceShelf, Value,
};
use crate::search_selection;
use serde_json::json;
use std::collections::HashSet;
use std::sync::{Arc, MutexGuard};

mod feed;

// When a script declares both variants Android uses cursors for search
// and page numbers for rankings. The account probe must test the same path.
pub(super) fn cursor_loader(caps: &Value, kind: &str) -> bool {
    match kind {
        "search" => caps["searchNext"] == true,
        "rank" => caps["ranking"] != true && caps["rankingNext"] == true,
        _ => false,
    }
}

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
    if crate::follow_day(stamp.clone(), String::new()).is_some() || stamp.parse::<u64>().is_ok() {
        return stamp;
    }
    info["tags"]
        .as_object()
        .into_iter()
        .flatten()
        .find_map(|(name, values)| {
            if name.is_empty() {
                return None;
            }
            let first = values.as_str().or_else(|| values[0].as_str())?;
            crate::follow_day(first.into(), name.clone()).map(|_| first.to_owned())
        })
        .unwrap_or_default()
}

fn text_values(v: &Value) -> impl Iterator<Item = &str> {
    v.as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
        .filter(|s| !s.trim().is_empty() && s.len() <= 1024)
        .take(256)
}

fn strings(v: &Value) -> Vec<String> {
    text_values(v).map(String::from).collect()
}

// Keep the flat book labels and the first namespace for older clients. Only
// detail actions distinguish equal keywords from different source groups.
fn detail_tags(raw: &Value) -> (Value, Vec<Value>) {
    let mut namespaces = serde_json::Map::new();
    let mut repeated = HashSet::new();
    let mut seen = HashSet::new();
    let pairs: Vec<_> = raw
        .as_object()
        .into_iter()
        .flatten()
        .flat_map(|(group, tags)| {
            let namespace = if group.len() <= 4096 {
                group.as_str()
            } else {
                ""
            };
            text_values(tags).map(move |tag| (namespace, tag))
        })
        .take(256)
        .filter(|pair| seen.insert(*pair))
        .collect();
    for &(namespace, tag) in &pairs {
        if namespaces.contains_key(tag) {
            repeated.insert(tag);
        } else {
            namespaces.insert(tag.into(), json!(namespace));
        }
    }
    let entries = pairs
        .into_iter()
        .map(|(namespace, tag)| {
            let label = if repeated.contains(tag) && !namespace.is_empty() {
                format!("{namespace} · {tag}")
            } else {
                tag.to_owned()
            };
            json!({"keyword":tag,"namespace":namespace,"label":label})
        })
        .collect();
    (Value::Object(namespaces), entries)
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
        let data = crate::SourceBook::parse(row, 0, Some(id)).ok_or("source_error")?;
        let cover = self.media.add(self.key, id, None, text(row, "cover"))?;
        let mut book = json!({"key":self.key,"id":id,"title":data.title,
            "subtitle":data.subtitle.unwrap_or_default(),"tags":data.tags,"cover":cover,"details":self.capabilities["info"]==true});
        if !data.description.is_empty() {
            book["description"] = json!(data.description);
        }
        if let Some(id) = data.favorite_id {
            book["favoriteId"] = json!(id);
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
        let (namespaces, entries) = detail_tags(&info["tags"]);
        Ok(
            json!({"book":book,"tagNamespaces":namespaces,"tagEntries":entries,"archives":self.capabilities["archives"],"tagTarget":self.capabilities["tagTarget"],"author":author,"description":text(&info,"description"),"rating":rating,
            "remote":self.capabilities["remote"],"updateTime":update_time(&info),"chapters":chapters,"related":related,"thumbnails":thumbs,"comments":comments}),
        )
    }

    fn pages(&mut self, req: &Value) -> Result<Value> {
        let id = field(req, "id")?;
        let chapter = text(req, "chapter");
        let group = req.get("group").and_then(Value::as_str);
        if chapter.len() > 8192 || group.is_some_and(|v| v.len() > 8192) {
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
            let position = media::Page {
                chapter: chapter.to_owned(),
                group: group.map(str::to_owned),
                index: images.len(),
            };
            images.push(self.media.add(self.key, id, Some(position), url)?);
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
        if (matches!(op, "suggest" | "tagInput") || (op == "feed" && text(req, "kind") == "search"))
            && crate::source_input::is_link(text(req, "keyword"))
        {
            return Err("invalid_arguments");
        }
        // A private or aggregate draft must not start the VM at all. Use only
        // the opt-in capabilities captured when the source was installed.
        if op == "suggest" && req["localOnly"] == true {
            let interactive = item.tag_callback && req["interactive"] != false;
            return labels::dictionary(req, item.tag_suggestions, interactive);
        }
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
        if op == "archiveEndpoint"
            && (!background || text(req, "scriptDigest") != item.script_digest())
        {
            return Err("stale");
        }
        let asset = if op == "image" {
            let ticket = field(req, "url")?;
            let asset = inner.media.get(&item.key, ticket)?;
            if let Some(value) = inner.media.cached(ticket) {
                drop(inner);
                return asset.view(self, ticket, value);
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
        let result = self.load(&item, req, asset.as_ref(), token.clone(), &mut batch);
        let mut inner = self.finish(&job, &token)?;
        let index = inner.registry.lookup(&item.key, self.external)?;
        let current = &inner.registry.items[index];
        if !current.enabled || current.session_id != item.session_id {
            return Err("stale");
        }
        if matches!(result, Err("login_expired")) && current.session == item.session {
            let mut registry = inner.registry.clone();
            let entry = &mut registry.items[index];
            entry.session.reset();
            entry.session_id = storage::ticket()?;
            self.vault.seal(entry)?;
            inner.cancel(&item.key);
            inner.media.revoke(&item.key);
            self.save(&mut inner, registry)?;
        }
        let (data, session) = result?;
        // Simultaneous readers may set cookies. A late snapshot can never
        // replace a more recent session or bring back a logged-out account.
        if session != item.session {
            let current = &inner.registry.items[index];
            let plan = crate::source_write(
                "data".into(),
                item.script_digest(),
                current.script_digest(),
                true,
                session.changed_media_fields(&item.session),
            )
            .ok_or("stale")?;
            if current.session == item.session {
                let mut registry = inner.registry.clone();
                let entry = &mut registry.items[index];
                entry.session = session;
                if entry.logged() != item.logged() {
                    entry.session_id = storage::ticket()?;
                }
                self.vault.seal(entry)?;
                self.save(&mut inner, registry)?;
                if plan.rotate_media {
                    // Retire the old session BEFORE publishing this response's
                    // new cover/page tickets. A fetch using an old ticket cannot
                    // populate a different account's cache.
                    inner.cancel(&item.key);
                    inner.media.revoke(&item.key);
                    if asset.is_some() {
                        return Err("stale");
                    }
                }
            } else if plan.rotate_media {
                return Err("stale");
            }
        }
        inner.media.publish(batch, &item);
        if let Some(asset) = asset {
            inner.media.cache(text(req, "url"), &data);
            drop(inner);
            return asset.view(self, text(req, "url"), data);
        }
        Ok(data)
    }

    fn load(
        &self,
        item: &Item,
        req: &Value,
        asset: Option<&media::Media>,
        token: Arc<SourceCancellation>,
        batch: &mut media::Batch,
    ) -> Result<(Value, super::Session)> {
        let op = text(req, "op");
        if item.builtin == "komga" && op != "browseInfo" && !item.logged() {
            return Err("login_required");
        }
        let (vm, transport) = self.mount(item, token.clone(), text(req, "uiLanguage"))?;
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
        let snapshot = || -> Result<super::Session> {
            Ok(super::Session {
                data: invoke("#snapshot", json!([]))?,
                cookies: transport.snapshot()?,
                preferences: item.session.preferences.clone(),
            })
        };
        if let Some(media) = asset {
            let pixels = media.load(&transport, &token, &invoke).map_err(classify)?;
            return Ok((pixels, snapshot()?));
        }
        let meta: Value = serde_json::from_str(&vm.metadata()).map_err(|_| "invalid_source")?;
        let mut browser = Browser {
            key: &item.key,
            capabilities: &meta["capabilities"],
            invoke: &invoke,
            media: batch,
        };
        let mut response = match op {
            "direct" => {
                let keyword = field(req, "keyword")?.trim();
                let link = crate::source_input::is_link(keyword);
                let details = browser.capabilities["info"] == true;
                let matched = crate::source_match(
                    keyword.into(),
                    strings(&meta["domains"]),
                    meta["idMatch"].as_str().map(str::to_owned),
                );
                let id = match matched.as_str() {
                    "link" if details => scalar(&invoke("#link", json!([keyword]))?),
                    "id" if details => keyword.to_owned(),
                    _ => String::new(),
                };
                let id = (!id.trim().is_empty() && id.len() <= 8192).then_some(id);
                json!({"id":id,"link":link,"details":details})
            }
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
                let target = (scope == "category")
                    .then(|| browser.category(channel))
                    .transpose()?;
                let mut menu = browser.menu(scope, target.as_ref())?;
                menu["remote"] = browser.capabilities["remote"].clone();
                menu["ranking"] = json!(crate::source_forms::ranking(&json!(&item.ranking)));
                if meta["tagSuggestions"] == true {
                    menu["suggest"] = json!(true);
                }
                menu
            }
            "remoteList" | "remoteFolders" | "remoteCreate" | "remoteDelete" | "remoteFavorite" => {
                browser.remote(req)?
            }
            "suggest" => labels::suggest(&meta, req, &invoke)?,
            "tagInput" => labels::selection(&meta, req, &invoke)?,
            "tagTarget" => browser.tag_target(req)?,
            "feed" => browser.feed(req)?,
            "detail" => browser.detail(req)?,
            "archives" | "archiveEndpoint" if browser.capabilities["archives"] == true => {
                let id = field(req, "id")?;
                let list = invoke("comic.archive.getArchives", json!([id]))?;
                let mut seen = HashSet::new();
                let mut rows = Vec::new();
                for row in list.as_array().ok_or("source_error")? {
                    let aid = scalar(&row["id"]);
                    if aid.trim().is_empty() || aid.len() > 8192 || !seen.insert(aid.clone()) {
                        continue;
                    }
                    let title = row["title"]
                        .as_str()
                        .filter(|s| !s.trim().is_empty())
                        .unwrap_or(&aid);
                    rows.push(
                        json!({"id":aid,"title":title,"description":text(row,"description")}),
                    );
                    if rows.len() > 256 {
                        return Err("limit");
                    }
                }
                if op == "archives" {
                    json!({"items":rows,"scriptDigest":item.script_digest()})
                } else {
                    // Only a queued transfer can resolve a URL. Never send it
                    // back to native clients or store it with a reading list.
                    let aid = field(req, "archive")?;
                    if !seen.contains(aid) {
                        return Err("stale");
                    }
                    invoke("comic.archive.getDownloadUrl", json!([id, aid]))?
                }
            }
            "pages" => browser.pages(req)?,
            _ => return Err("unsupported"),
        };
        if meta["labels"] == true || meta["translateTags"] == true {
            labels::browse(&mut response, &meta, req, &invoke)?;
        }
        Ok((response, snapshot()?))
    }
}
