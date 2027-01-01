use super::{
    network::{fetch, https},
    text, Backend, Item, Registry, Result, SourceCancellation, MAX_SCRIPT,
};
use regex_lite::Regex;
use semver::Version;
use serde_json::{json, Value};
use std::collections::BTreeSet;
use url::Url;

const OFFICIAL: &str = "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json";
const COMMUNITY: &str =
    "https://raw.githubusercontent.com/Souitou-iop/venerax-configs-enhanced/main/index.json";
const XKCD: &str = include_str!("xkcd.js");
const KOMGA: &str = include_str!("komga.js");

fn location(s: &str) -> Result<Url> {
    let url = https(s)?;
    if url.query().is_some() || url.fragment().is_some() {
        return Err("invalid_origin");
    }
    Ok(url)
}

fn valid_key(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 256
        && s != "__proto__"
        && s.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
}

pub(super) fn list(
    backend: &dyn Backend,
    input: &str,
    token: &SourceCancellation,
) -> Result<Value> {
    let (base, data) = match input {
        "official" => (
            location(OFFICIAL)?,
            include_str!("../../../core/jsengine/src/main/assets/catalogs/venera.json").to_owned(),
        ),
        "community" => (
            location(COMMUNITY)?,
            include_str!("../../../core/jsengine/src/main/assets/catalogs/community.json")
                .to_owned(),
        ),
        _ => {
            let base = location(input)?;
            let data = fetch(backend, &base, token)?;
            (base, data)
        }
    };
    let entries: Vec<Value> = serde_json::from_str(&data).map_err(|_| "invalid_source")?;
    if entries.len() > 2048 {
        return Err("limit");
    }
    let mut keys = BTreeSet::new();
    let mut out = Vec::new();
    for entry in entries {
        let key = text(&entry, "key");
        let name = text(&entry, "name");
        let version = text(&entry, "version");
        let explicit = text(&entry, "url").trim();
        let file = text(&entry, "fileName");
        let file = if file.is_empty() {
            text(&entry, "filename")
        } else {
            file
        };
        let path = if explicit.is_empty() { file } else { explicit };
        if path.is_empty()
            || path.contains('\\')
            || path.starts_with("//")
            || (explicit.is_empty() && Url::parse(path).is_ok())
            || !valid_key(key)
            || name.trim().is_empty()
            || parse(version).is_err()
        {
            continue;
        }
        if let Ok(url) = base
            .join(path)
            .map_err(|_| "invalid_origin")
            .and_then(|u| location(u.as_str()))
        {
            let filename = url.path().rsplit('/').next().unwrap_or_default();
            if !filename.ends_with(".js")
                || !filename
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
            {
                continue;
            }
            if !keys.insert(key.to_owned()) {
                return Err("invalid_source");
            }
            // Match ComicSourceParser's corrections for the bundled original index.
            let version = match (input, key, version) {
                ("official", "ehentai", "1.1.8") | ("official", "lanraragi", "1.1.0") => "1.2.0",
                ("official", "manwaba", "1.0.2") => "1.0.3",
                _ => version,
            };
            out.push(json!({"name":name,"version":version,"key":key,"url":url.as_str()}));
        }
    }
    if out.is_empty() {
        return Err("invalid_source");
    }
    Ok(Value::Array(out))
}

// Only literal metadata is inspected before confirmation. On commit the runtime
// metadata must match, even if a comment or nested object fooled this scanner.
fn literal(script: &str, field: &str) -> Result<String> {
    let pattern =
        format!(r#"(?m)(?:^|[;{{])\s*(?:this\.)?{field}\s*=\s*["']([^"'\r\n]{{1,256}})["']"#);
    Regex::new(&pattern)
        .unwrap()
        .captures(script)
        .map(|c| c[1].to_owned())
        .ok_or("invalid_source")
}
fn suggest(script: &str) -> Result<Vec<String>> {
    let re = Regex::new(r#"https://[a-zA-Z0-9._:\[\]-]+"#).unwrap();
    let mut origins = BTreeSet::new();
    for m in re.find_iter(script) {
        if let Ok(url) = https(m.as_str()) {
            origins.insert(url.origin().ascii_serialization());
            if origins.len() > 64 {
                return Err("limit");
            }
        }
    }
    Ok(origins.into_iter().collect())
}

pub(super) fn approved(input: &Value) -> Result<Vec<String>> {
    let list = input.as_array().ok_or("invalid_origin")?;
    if list.len() > 64 {
        return Err("limit");
    }
    let mut origins = BTreeSet::new();
    for v in list {
        let url = location(v.as_str().ok_or("invalid_origin")?)?;
        if url.path() != "/" {
            return Err("invalid_origin");
        }
        origins.insert(url.origin().ascii_serialization());
    }
    Ok(origins.into_iter().collect())
}

pub(super) fn script(item: &Item, external: bool) -> Result<String> {
    match item.builtin.as_str() {
        "xkcd" if item.key == "xkcd" => Ok(XKCD.to_owned()),
        "komga" if item.key == "komga" => Ok(KOMGA.to_owned()),
        "" if external => Ok(item.script.clone()),
        _ => Err("denied"),
    }
}

pub(super) fn prepare(
    backend: &dyn Backend,
    req: &Value,
    token: &SourceCancellation,
) -> Result<Item> {
    let builtin = text(req, "builtin");
    let mut item = Item {
        enabled: true,
        builtin: builtin.into(),
        ..Item::default()
    };
    if ["builtin", "url", "script"]
        .iter()
        .filter(|name| !text(req, name).is_empty())
        .count()
        != 1
    {
        return Err("invalid_arguments");
    }
    match builtin {
        "xkcd" => {
            item.origins = vec![
                "https://xkcd.com".to_owned(),
                "https://imgs.xkcd.com".to_owned(),
            ]
        }
        "komga" => {
            let server = location(text(req, "server"))?;
            item.server = server.as_str().trim_end_matches('/').to_owned();
            item.origins = vec![server.origin().ascii_serialization()];
        }
        "" => {
            let address = text(req, "url");
            item.script = if address.is_empty() {
                text(req, "script").to_owned()
            } else {
                let src = location(address)?;
                item.url = src.to_string();
                fetch(backend, &src, token)?
            };
            if item.script.len() > MAX_SCRIPT {
                return Err("limit");
            }
            item.origins = suggest(&item.script)?;
        }
        _ => return Err("unsupported"),
    }
    item.key = builtin.to_owned();
    let content = script(&item, true)?;
    item.key = literal(&content, "key")?;
    item.name = literal(&content, "name")?;
    item.version = literal(&content, "version")?;
    if item.name.trim().is_empty()
        || !valid_key(&item.key)
        || (builtin.is_empty() && matches!(item.key.as_str(), "xkcd" | "komga"))
    {
        return Err("invalid_source");
    }
    let expected = text(req, "key");
    if !expected.is_empty() && expected != item.key {
        return Err("wrong_source");
    }
    let minimum = text(req, "minimum");
    if !minimum.is_empty()
        && parse(&item.version)?
            .cmp_precedence(&parse(minimum)?)
            .is_lt()
    {
        return Err("older_version");
    }
    Ok(item)
}

fn parse(v: &str) -> Result<Version> {
    Version::parse(v.trim_start_matches('v')).map_err(|_| "invalid_source")
}

pub(super) fn check_version(registry: &Registry, item: &Item) -> Result<()> {
    let next = parse(&item.version)?;
    if let Some(old) = registry.items.iter().find(|i| i.key == item.key) {
        if old.builtin != item.builtin {
            return Err("wrong_source");
        }
        if next.cmp_precedence(&parse(&old.version)?).is_lt() {
            return Err("older_version");
        }
    }
    Ok(())
}

pub(super) fn metadata(item: &mut Item, encoded: &str) -> Result<()> {
    let data: Value = serde_json::from_str(encoded).map_err(|_| "invalid_source")?;
    if text(&data, "key") != item.key
        || text(&data, "name") != item.name
        || text(&data, "version") != item.version
    {
        return Err("invalid_source");
    }
    let caps = &data["capabilities"];
    item.search = caps["search"] == true || caps["searchNext"] == true;
    item.login = caps["login"] == true;
    let strings = |field: &str| -> Vec<String> {
        data[field]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
            .filter(|s| !s.trim().is_empty() && s.len() <= 512)
            .take(64)
            .map(str::to_owned)
            .collect()
    };
    item.cookies = strings("cookies");
    if caps["ranking"] == true || caps["rankingNext"] == true {
        item.ranking = strings("ranking");
        if item.ranking.is_empty() {
            item.ranking.push("day".to_owned())
        }
    }
    let allowed = |field: &str| {
        https(text(&data, field))
            .ok()
            .filter(|u| item.origins.contains(&u.origin().ascii_serialization()))
            .map(String::from)
            .unwrap_or_default()
    };
    item.website = allowed("website");
    item.register = allowed("register");
    if item.url.is_empty() && item.builtin.is_empty() {
        if let Ok(url) = location(text(&data, "url")) {
            item.url = url.into()
        }
    }
    Ok(())
}

// Checking for updates is explicitly requested. Inspect the advertised versions
// without running third-party code, and never grant permissions during a check.
pub(super) fn updates(
    backend: &dyn Backend,
    installed: Vec<(String, String, String)>,
    token: &SourceCancellation,
) -> Result<Value> {
    let mut items = Vec::new();
    let mut failed = Vec::new();
    for (key, url, version) in installed {
        if token.is_cancelled() {
            return Err("cancelled");
        }
        let check = prepare(backend, &json!({"key":key,"url":url}), token).and_then(|candidate| {
            let newer = parse(&candidate.version)?
                .cmp_precedence(&parse(&version)?)
                .is_gt();
            if newer {
                items.push(
                    json!({"key":key,"name":candidate.name,"version":candidate.version,"url":url}),
                );
            }
            Ok(())
        });
        if check.is_err() {
            failed.push(key);
        }
    }
    Ok(json!({"items":items,"failed":failed}))
}
