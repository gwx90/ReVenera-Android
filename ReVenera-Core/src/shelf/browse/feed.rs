//! Stable category targets and the portable feed protocol. Requests carry
//! the successful page history owned by this query, not by the source VM.
use super::{field, options, scalar, text, Browser, Result};
use crate::{browse_page, browse_request, search_keyword, BrowseJump};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::HashSet;

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
struct History {
    last_page: Option<i32>,
    known_cursors: Option<Vec<String>>,
    cursor: Option<String>,
    page: Option<i32>,
}

impl BrowseJump {
    fn kind(&self) -> &str {
        if self.category {
            "category"
        } else {
            "search"
        }
    }

    fn channel(&self, with_defaults: bool) -> String {
        // Older saved categories have three fields. New defaults are omitted
        // unless needed so existing channel selections remain valid.
        if !self.category {
            json!(["search", self.keyword, self.options])
        } else if with_defaults && !self.options.is_empty() {
            json!(["category", self.keyword, self.param, self.options])
        } else {
            json!(["category", self.keyword, self.param])
        }
        .to_string()
    }

    fn from_channel(channel: &str) -> Result<Self> {
        let data: Value = serde_json::from_str(channel).map_err(|_| "invalid_arguments")?;
        let (category, param, options) = match data.as_array().map(Vec::as_slice) {
            Some([kind, _, values]) if kind == "search" => (false, None, Some(values)),
            Some([kind, _, param, extra @ ..]) if kind == "category" && extra.len() <= 1 => (
                true,
                if param.is_null() {
                    None
                } else {
                    Some(param.as_str().ok_or("invalid_arguments")?.to_owned())
                },
                extra.first(),
            ),
            _ => return Err("invalid_arguments"),
        };
        let keyword = data[1].as_str().ok_or("invalid_arguments")?.to_owned();
        let options = options
            .map(|o| serde_json::from_value(o.clone()).map_err(|_| "invalid_arguments"))
            .transpose()?
            .unwrap_or_default();
        let target = Self {
            category,
            keyword,
            param,
            options,
        };
        target.validate()?;
        Ok(target)
    }

    fn validate(&self) -> Result<()> {
        if self.keyword.trim().is_empty()
            || self.keyword.len() > 4096
            || self.options.len() > 32
            || self.options.iter().any(|v| v.len() > 4096)
            || self.param.as_ref().is_some_and(|s| s.len() > 4096)
        {
            Err("invalid_arguments")
        } else {
            Ok(())
        }
    }
}

impl Browser<'_> {
    fn supports(&self, jump: &BrowseJump) -> bool {
        if jump.category {
            self.capabilities["category"] == true
        } else {
            self.capabilities["search"] == true || self.capabilities["searchNext"] == true
        }
    }

    pub(super) fn tag_target(&self, req: &Value) -> Result<Value> {
        let keyword = field(req, "keyword")?;
        let namespace = text(req, "namespace");
        if namespace.len() > 4096 || keyword.len() > 4096 {
            return Err("invalid_arguments");
        }
        let target = if self.capabilities["tagTarget"] == true {
            let raw = (self.invoke)("comic.onClickTag", json!([namespace, keyword]))?;
            let fallback = if namespace.trim().is_empty() {
                keyword.into()
            } else {
                format!("{namespace}:{keyword}")
            };
            BrowseJump::decode(&raw, &fallback)
        } else {
            BrowseJump {
                keyword: keyword.into(),
                ..BrowseJump::default()
            }
        };
        target.validate()?;
        if !self.supports(&target) {
            return Err("unsupported");
        }
        let channel = if target.category {
            target.channel(false)
        } else {
            String::new()
        };
        if channel.len() > 8192 {
            return Err("limit");
        }
        Ok(
            json!({"kind":target.kind(),"keyword":target.keyword,"channel":channel,"options":target.options}),
        )
    }

    pub(super) fn menu(&self, scope: &str, target: Option<&BrowseJump>) -> Result<Value> {
        let args = match target {
            Some(jump) => json!([scope, jump.kind(), jump.keyword, jump.param]),
            None => json!([scope]),
        };
        let mut menu = (self.invoke)("#menu", args)?;
        let caps = self.capabilities;
        menu["search"] = json!(caps["search"] == true || caps["searchNext"] == true);
        menu["read"] = caps["pages"].clone();
        menu["details"] = caps["info"].clone();
        menu["suggest"] = caps["suggest"].clone();
        for name in ["filters", "categoryFilters"] {
            let category = target
                .filter(|j| name == "categoryFilters" && j.category)
                .map_or("", |j| j.keyword.as_str());
            let groups: Vec<_> = crate::source_forms::filters(&menu[name])
                .into_iter()
                .filter(|g| crate::source_forms::visible(&g.show_when, &g.not_show_when, category))
                .map(|mut g| {
                    if g.title.is_empty() {
                        g.title = "筛选".into();
                    }
                    g
                })
                .collect();
            menu[name] = json!(groups);
        }
        let mut seen = HashSet::new();
        let mut categories = vec![];
        let parts = menu["categories"].as_array().into_iter().flatten();
        for item in parts
            .flat_map(|part| crate::source_browse::category_items(part, part["dynamic"] == true))
        {
            let title = item.title;
            let jump = item.target.unwrap_or_else(|| BrowseJump {
                keyword: title.clone(),
                ..Default::default()
            });
            if !self.supports(&jump) || jump.validate().is_err() {
                continue;
            }
            let id = jump.channel(true);
            if id.len() <= 8192 && seen.insert(id.clone()) {
                categories.push(json!({"id":id,"title":title}));
            }
        }
        menu["categories"] = json!(categories);
        if let Some(jump) = target {
            let groups = menu["categoryFilters"]
                .as_array_mut()
                .ok_or("source_error")?;
            for (group, default) in groups.iter_mut().zip(&jump.options) {
                if group["options"]
                    .as_array()
                    .is_some_and(|a| a.iter().any(|o| text(o, "id") == default))
                {
                    group["value"] = json!(default);
                }
            }
        }
        Ok(menu)
    }

    pub(super) fn category(&self, channel: &str) -> Result<BrowseJump> {
        if channel.len() > 8192 {
            return Err("invalid_arguments");
        }
        let jump = BrowseJump::from_channel(channel)?;
        if !self.supports(&jump) {
            return Err("unsupported");
        }
        Ok(jump)
    }

    pub(super) fn feed(&mut self, req: &Value) -> Result<Value> {
        let History {
            last_page,
            known_cursors,
            cursor,
            page,
        } = History::deserialize(req).map_err(|_| "invalid_arguments")?;
        let page = page.unwrap_or(1);
        let known = known_cursors.unwrap_or_default();
        let cursor = cursor.filter(|s| !s.is_empty());
        let channel = text(req, "channel");
        if page < 1
            || last_page.is_some_and(|p| p < 0)
            || known.len() > 32
            || known.iter().any(|v| v.len() > 16384)
            || text(req, "keyword").len() > 4096
            || channel.len() > 8192
        {
            return Err("invalid_arguments");
        }
        let requested = text(req, "kind");
        let target = (requested == "category")
            .then(|| self.category(channel))
            .transpose()?;
        let kind = target.as_ref().map_or(requested, BrowseJump::kind);
        let cursor_paged = match kind {
            "search" | "category" | "rank" => super::cursor_loader(self.capabilities, kind),
            "discover" => {
                let menu = self.menu("basic", None)?;
                let entry = menu["discover"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .find(|e| text(e, "id") == channel)
                    .ok_or("unsupported")?;
                entry["cursorPaged"] == true
            }
            _ => return Err("unsupported"),
        };
        let operation = browse_request(
            kind.into(),
            channel.into(),
            cursor_paged,
            page,
            cursor.clone(),
        )
        .ok_or("invalid_arguments")?;
        let position = if cursor_paged {
            json!(cursor)
        } else {
            json!(page)
        };
        let result = match kind {
            "rank" => (self.invoke)(&operation, json!([channel, position]))?,
            "discover" => {
                // Android addresses explore[0].load. The VM accepts a list of
                // dotted segments and cannot choose a different function.
                let path = operation.replace('[', ".").replace(']', "");
                (self.invoke)("#feed", json!([channel, path, position]))?
            }
            _ => {
                let menu = self.menu(requested, target.as_ref())?;
                let groups = &menu[if target.is_some() {
                    "categoryFilters"
                } else {
                    "filters"
                }];
                let mut selected = options(groups, &req["options"])?;
                if selected.is_empty() {
                    if let Some(jump) = &target {
                        selected = jump.options.clone();
                    }
                }
                let args = match &target {
                    Some(jump) if jump.category => {
                        json!([jump.keyword, jump.param, selected, page])
                    }
                    _ => {
                        let lang = match text(req, "language") {
                            "zh" => "chinese",
                            "en" => "english",
                            "ja" => "japanese",
                            other => other,
                        };
                        let keyword = target
                            .as_ref()
                            .map_or(text(req, "keyword"), |t| t.keyword.as_str());
                        if crate::source_input::is_link(keyword) {
                            return Err("invalid_arguments");
                        }
                        json!([
                            search_keyword(self.key.into(), keyword.into(), lang.into()),
                            selected,
                            position
                        ])
                    }
                };
                (self.invoke)(&operation, args)?
            }
        };
        if !result["comics"].is_array() {
            return Err("source_error");
        }
        let comics = self.books(&result["comics"])?;
        let last = scalar(&result["maxPage"])
            .parse::<i32>()
            .ok()
            .filter(|p| *p >= 0)
            .or(last_page);
        let continuation = browse_page(
            cursor_paged,
            page,
            cursor,
            Some(scalar(&result["next"])),
            known,
            last,
            !comics.is_empty(),
        );
        Ok(
            json!({"comics":comics,"more":continuation.more,"cursor":continuation.next.unwrap_or_default(),"lastPage":last}),
        )
    }
}
