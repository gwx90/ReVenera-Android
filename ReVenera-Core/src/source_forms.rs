//! Data-only declarations shared by the Android adapter and the shelf.
//! The VM owns callbacks. Selection keys stay independent of localized titles.
use serde_json::Value;
use std::collections::HashMap;

#[derive(Debug, PartialEq, serde::Serialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct SourceChoice {
    pub id: String,
    pub title: String,
}

#[derive(Debug, PartialEq, serde::Serialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct SourceFilter {
    pub title: String,
    pub options: Vec<SourceChoice>,
    pub value: String,
    #[serde(skip)]
    pub show_when: Vec<String>,
    #[serde(skip)]
    pub not_show_when: Vec<String>,
}

fn scalar(value: &Value) -> Option<String> {
    match value {
        Value::String(s) => Some(s.clone()),
        Value::Number(_) | Value::Bool(_) => Some(value.to_string()),
        _ => None,
    }
}

fn items(value: &Value) -> impl Iterator<Item = &Value> {
    value.as_array().into_iter().flatten().take(256)
}

fn names(value: &Value) -> Vec<String> {
    items(value)
        .filter_map(scalar)
        .filter(|s| !s.is_empty())
        .collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_filter_visible(
    show_when: Vec<String>,
    not_show_when: Vec<String>,
    category: String,
) -> bool {
    visible(&show_when, &not_show_when, &category)
}

pub(crate) fn visible(show: &[String], hide: &[String], category: &str) -> bool {
    !hide.iter().any(|s| s == category) && (show.is_empty() || show.iter().any(|s| s == category))
}

fn choice_list(input: impl Iterator<Item = SourceChoice>) -> Vec<SourceChoice> {
    let mut seen = HashMap::new();
    let mut choices = vec![];
    for item in input {
        let index = *seen.entry(item.id.clone()).or_insert(choices.len());
        if index == choices.len() {
            choices.push(item);
        } else {
            choices[index] = item;
        }
    }
    choices
}

fn default_value(options: &[SourceChoice], value: Option<String>) -> Option<String> {
    value
        .filter(|v| options.iter().any(|o| &o.id == v))
        .or_else(|| options.first().map(|o| o.id.clone()))
}

pub(crate) fn filters(raw: &Value) -> Vec<SourceFilter> {
    items(raw)
        .take(32)
        .filter_map(|group| {
            let options = choice_list(items(&group["options"]).filter_map(|item| {
                let (id, title) = item.as_str()?.split_once('-')?;
                (!id.is_empty()).then(|| SourceChoice {
                    id: id.into(),
                    title: title.into(),
                })
            }));
            let default = scalar(&group["default"]).map(|s| s.trim_matches('"').into());
            Some(SourceFilter {
                title: scalar(&group["label"]).unwrap_or_default(),
                value: default_value(&options, default)?,
                options,
                show_when: names(&group["showWhen"]),
                not_show_when: names(&group["notShowWhen"]),
            })
        })
        .collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_filters(raw_json: String) -> Vec<SourceFilter> {
    serde_json::from_str::<Value>(&raw_json).map_or_else(|_| vec![], |raw| filters(&raw))
}

#[derive(Debug, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct SourceField {
    pub key: String,
    pub kind: String,
    pub title: String,
    pub value: String,
    pub options: Vec<SourceChoice>,
    pub validator: Option<String>,
    pub button_text: String,
}

pub(crate) fn fields(raw: &Value) -> Vec<SourceField> {
    items(raw)
        .filter_map(|entry| {
            let key = entry["key"]
                .as_str()
                .filter(|key| !key.trim().is_empty() && key.len() <= 256)?;
            let spec = &entry["spec"];
            let kind = spec["type"].as_str()?;
            let current = if entry["current"].is_null() {
                &spec["default"]
            } else {
                &entry["current"]
            };
            let mut options = vec![];
            let value = match kind {
                "select" => {
                    options = choice_list(items(&spec["options"]).filter_map(|choice| {
                        let id = scalar(&choice["value"])?;
                        Some(SourceChoice {
                            title: scalar(&choice["text"]).unwrap_or_else(|| id.clone()),
                            id,
                        })
                    }));
                    default_value(&options, scalar(current))?
                }
                "switch" => (current == true).to_string(),
                "input" => scalar(current).unwrap_or_default(),
                "callback" if entry["callback"] == true => String::new(),
                _ => return None,
            };
            let label = |name: &str| spec[name].as_str().filter(|s| !s.trim().is_empty());
            Some(SourceField {
                key: key.into(),
                kind: kind.into(),
                title: label("title").unwrap_or(key).into(),
                button_text: label("buttonText").unwrap_or("执行").into(),
                validator: label("validator").map(str::to_owned),
                value,
                options,
            })
        })
        .take(128)
        .collect()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_settings(raw_json: String) -> Vec<SourceField> {
    serde_json::from_str::<Value>(&raw_json).map_or_else(|_| vec![], |raw| fields(&raw))
}

// Keep the established SourceShelf wire format, without exposing validators or VM handles.
#[cfg(feature = "sources")]
pub(crate) fn settings_menu(rows: &Value) -> Value {
    use serde_json::json;
    Value::Array(
        fields(rows)
            .into_iter()
            .map(|field| {
                let options: Vec<_> = field
                    .options
                    .into_iter()
                    .map(|o| json!({"value":o.id,"text":o.title}))
                    .collect();
                json!({"key":field.key, "type":field.kind,"title":field.title, "value":field.value,
            "buttonText":field.button_text,"options":options})
            })
            .collect(),
    )
}

#[cfg(feature = "shelf")]
pub(crate) fn ranking(raw: &Value) -> Vec<SourceChoice> {
    choice_list(items(raw).filter_map(|item| {
        let text = item.as_str()?;
        let (id, title) = text.split_once('-').unwrap_or((text, text));
        (!id.trim().is_empty()).then(|| SourceChoice {
            id: id.into(),
            title: title.into(),
        })
    }))
}
