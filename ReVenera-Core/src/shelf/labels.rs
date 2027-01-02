//! Request translations only for display fields, in one batch per response.
//! IDs, namespaces, option values, category channels and search terms stay raw.
use super::{text, Result};
use serde_json::{json, Value};
use std::collections::BTreeSet;

type Invoke<'a> = dyn Fn(&str, Value) -> Result<Value> + 'a;

fn lookup(names: BTreeSet<&str>, invoke: &Invoke<'_>) -> Result<Value> {
    if names.is_empty() {
        return Ok(Value::Null);
    }
    let names: Vec<_> = names
        .into_iter()
        .filter(|n| !n.is_empty() && n.len() <= 4096)
        .take(4096)
        .collect();
    invoke("#labels", json!(names))
}

fn localized<'a>(dict: &'a Value, key: &'a str) -> &'a str {
    dict.get(key)
        .and_then(Value::as_str)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(key)
}

fn replace(row: &mut Value, field: &str, dict: &Value) {
    if let Some(label) = dict.get(text(row, field)).and_then(Value::as_str) {
        row[field] = json!(label);
    }
}

fn rows<'a>(value: &'a Value, key: &str) -> impl Iterator<Item = &'a Value> {
    value[key].as_array().into_iter().flatten()
}

fn rows_mut<'a>(value: &'a mut Value, key: &str) -> impl Iterator<Item = &'a mut Value> {
    value
        .get_mut(key)
        .and_then(Value::as_array_mut)
        .into_iter()
        .flatten()
}

pub(super) fn settings(fields: &mut Value, invoke: &Invoke<'_>) -> Result<()> {
    let fields = fields.as_array_mut().ok_or("source_error")?;
    let mut names = BTreeSet::new();
    for field in fields.iter() {
        names.insert(text(field, "title"));
        names.insert(text(field, "buttonText"));
        names.extend(rows(field, "options").map(|o| text(o, "text")));
    }
    let dict = lookup(names, invoke)?;
    for field in fields {
        replace(field, "title", &dict);
        replace(field, "buttonText", &dict);
        for option in rows_mut(field, "options") {
            replace(option, "text", &dict);
        }
    }
    Ok(())
}

fn tag_labels(book: &mut Value, dict: &Value, tags: Option<&crate::TagDictionary>) {
    let mut labels = serde_json::Map::new();
    for tag in rows(book, "tags").filter_map(Value::as_str) {
        if let Some(label) = dict.get(tag) {
            labels.insert(tag.to_owned(), label.clone());
        } else if let Some(tags) = tags {
            let label = tags.translate(tag.into());
            if label != tag {
                labels.insert(tag.into(), json!(label));
            }
        }
    }
    if !labels.is_empty() {
        if let Some(existing) = book.get_mut("tagLabels").and_then(Value::as_object_mut) {
            existing.extend(labels);
        } else {
            book["tagLabels"] = Value::Object(labels);
        }
    }
}

fn language(req: &Value) -> crate::SourceLanguage {
    crate::source_language(text(req, "uiLanguage").to_owned(), "zh_CN".into())
}

pub(super) fn suggest(meta: &Value, req: &Value, invoke: &Invoke<'_>) -> Result<Value> {
    let keyword = text(req, "keyword");
    if keyword.len() > 4096 {
        return Err("invalid_arguments");
    }
    let tags = if meta["capabilities"]["suggest"] == true {
        let reply = invoke("search.suggest", json!([keyword]))?;
        crate::source_content::flat_tags(&reply)
    } else if meta["tagSuggestions"] == true {
        vec![]
    } else {
        return Err("unsupported");
    };
    if !tags.is_empty() {
        return Ok(json!({"tags":tags}));
    }
    dictionary(
        req,
        meta["tagSuggestions"] == true,
        meta["tagCallback"] == true && req["interactive"] != false,
    )
}

pub(super) fn dictionary(req: &Value, enabled: bool, interactive: bool) -> Result<Value> {
    let keyword = text(req, "keyword");
    if keyword.len() > 4096 {
        return Err("invalid_arguments");
    }
    let mut tags = Vec::new();
    let mut data = json!({});
    if enabled {
        let db = crate::tags::built_in(language(req).traditional);
        let token = keyword.rsplit(' ').next().unwrap_or_default();
        let mut labels = serde_json::Map::new();
        let mut custom = vec![];
        for hit in db.matches(token.into()) {
            let term = crate::source_tag_query(
                keyword.into(),
                hit.namespace.clone(),
                hit.key.clone(),
                None,
            );
            if tags.contains(&term) || term.len() > 4096 {
                continue;
            }
            labels.insert(
                term.clone(),
                json!(format!(
                    "{}:{} · {}",
                    hit.namespace, hit.key, hit.translation
                )),
            );
            if interactive {
                custom.push(term.clone());
            }
            tags.push(term);
        }
        if !custom.is_empty() {
            data["customTags"] = json!(custom);
        }
        data["tagLabels"] = Value::Object(labels);
    }
    data["tags"] = json!(tags);
    Ok(data)
}

pub(super) fn selection(meta: &Value, req: &Value, invoke: &Invoke<'_>) -> Result<Value> {
    if meta["tagSuggestions"] != true || meta["tagCallback"] != true {
        return Err("unsupported");
    }
    let input = text(req, "keyword");
    if input.len() > 4096 {
        return Err("invalid_arguments");
    }
    let (prefix, ns, tag) = crate::tags::built_in(language(req).traditional)
        .selection(input)
        .ok_or("invalid_arguments")?;
    let result = invoke("search.onTagSuggestionSelected", json!([ns, tag]))?;
    let keyword = match result.as_str() {
        Some(value) if !value.trim().is_empty() => format!("{prefix}{value}"),
        _ => input.into(),
    };
    if keyword.len() > 4096 || crate::source_input::is_link(&keyword) {
        return Err("invalid_arguments");
    }
    Ok(json!({"keyword":keyword}))
}

pub(super) fn browse(
    data: &mut Value,
    meta: &Value,
    req: &Value,
    invoke: &Invoke<'_>,
) -> Result<()> {
    let sections = [
        "discover",
        "categories",
        "filters",
        "categoryFilters",
        "ranking",
    ];
    let mut names = BTreeSet::new();
    for section in sections {
        for item in rows(data, section) {
            names.insert(text(item, "title"));
            names.extend(rows(item, "options").map(|o| text(o, "title")));
        }
    }
    for book in [data as &Value, &data["book"]]
        .into_iter()
        .chain(rows(data, "comics"))
        .chain(rows(data, "related"))
    {
        names.extend(rows(book, "tags").filter_map(Value::as_str));
    }
    for entry in rows(data, "tagEntries") {
        names.insert(text(entry, "namespace"));
        names.insert(text(entry, "keyword"));
    }
    if names.is_empty() {
        return Ok(());
    }
    let lang = language(req);
    let tags = (meta["translateTags"] == true && lang.chinese)
        .then(|| crate::tags::built_in(lang.traditional));
    let dict = if meta["labels"] == true {
        lookup(names, invoke)?
    } else {
        Value::Null
    };
    if tags.is_none() && dict.as_object().is_none_or(|d| d.is_empty()) {
        return Ok(());
    }
    for section in sections {
        for item in rows_mut(data, section) {
            if section == "categories" && dict.get(text(item, "title")).is_some() {
                item["rawTitle"] = item["title"].clone();
            }
            replace(item, "title", &dict);
            for option in rows_mut(item, "options") {
                replace(option, "title", &dict);
            }
        }
    }
    tag_labels(data, &dict, tags);
    if let Some(book) = data.get_mut("book") {
        tag_labels(book, &dict, tags);
    }
    for section in ["comics", "related"] {
        for book in rows_mut(data, section) {
            tag_labels(book, &dict, tags);
        }
    }
    for entry in rows_mut(data, "tagEntries") {
        let keyword = text(entry, "keyword");
        let namespace = text(entry, "namespace");
        let mut label = localized(&dict, keyword).to_owned();
        let mut group = localized(&dict, namespace).to_owned();
        if let Some(tags) = tags {
            if label == keyword {
                label = tags.translate_in(keyword.into(), namespace.into());
            }
            if group == namespace {
                group = tags.category(namespace.into());
            }
        }
        entry["label"] = if text(entry, "label") != keyword {
            json!(format!("{group} · {label}"))
        } else {
            json!(label)
        };
    }
    Ok(())
}
