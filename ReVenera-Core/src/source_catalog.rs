//! Parse a source catalog without executing the listed code. Android also
//! reads existing local lists with relative paths or an explicit HTTP base.
use crate::source_host::{valid_source_key, version};
use serde_json::Value;
use std::collections::HashSet;
use url::Url;

pub(crate) const OFFICIAL: &str =
    "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json";

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, serde::Serialize)]
pub struct SourceCatalogRow {
    pub name: String,
    pub key: String,
    pub version: String,
    #[serde(skip_serializing)]
    pub file_name: String,
    pub url: String,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Error))]
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum SourceCatalogError {
    #[error("invalid_origin")]
    InvalidOrigin,
    #[error("invalid_source")]
    InvalidSource,
    #[error("duplicate_key")]
    DuplicateKey,
    #[error("limit")]
    Limit,
}

fn valid_url(url: &Url, legacy: bool) -> bool {
    (url.scheme() == "https" || (legacy && url.scheme() == "http"))
        && url.has_host()
        && url.username().is_empty()
        && url.password().is_none()
        && (legacy || (url.query().is_none() && url.fragment().is_none()))
}

fn valid_file(file: &str) -> bool {
    let Some(stem) = file.strip_suffix(".js") else {
        return false;
    };
    let stem = if let Some((prefix, suffix)) = stem.split_once('(') {
        if !suffix
            .strip_suffix(')')
            .is_some_and(|s| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit()))
        {
            return false;
        }
        prefix
    } else {
        stem
    };
    !stem.is_empty()
        && stem
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
}

fn field<'a>(row: &'a Value, key: &str) -> &'a str {
    row[key].as_str().unwrap_or_default()
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_catalog(
    data: String,
    base: Option<String>,
    legacy: bool,
) -> Result<Vec<SourceCatalogRow>, SourceCatalogError> {
    use SourceCatalogError::*;
    if data.len() > 4 << 20 {
        return Err(Limit);
    }
    let official = base.as_deref() == Some(OFFICIAL);
    let url = base
        .as_deref()
        .map(|b| {
            Url::parse(b)
                .ok()
                .filter(|u| !b.contains(['\\', '\n', '\r', '\t']) && valid_url(u, legacy))
                .ok_or(InvalidOrigin)
        })
        .transpose()?;
    let root: Value = serde_json::from_str(&data).map_err(|_| InvalidSource)?;
    let entries = root
        .as_array()
        .or_else(|| {
            ["sources", "items", "catalog"]
                .iter()
                .find_map(|k| root[*k].as_array())
        })
        .ok_or(InvalidSource)?;
    if entries.len() > 2048 {
        return Err(Limit);
    }
    let mut keys = HashSet::new();
    let mut rows = vec![];
    for row in entries {
        let key = field(row, "key");
        let name = field(row, "name").trim();
        let ver = field(row, "version");
        let explicit = field(row, "url").trim();
        let mut file = field(row, "fileName");
        if file.is_empty() {
            file = field(row, "filename");
        }
        let path = if explicit.is_empty() { file } else { explicit };
        if !valid_source_key(key)
            || name.is_empty()
            || version(ver).is_none()
            || path.is_empty()
            || path.len() > 8192
            || path.contains(['\\', '\n', '\r', '\t'])
            || path.starts_with("//")
            || (explicit.is_empty() && Url::parse(path).is_ok())
        {
            continue;
        }
        let (address, filename) = match Url::options().base_url(url.as_ref()).parse(path) {
            Ok(u) if valid_url(&u, legacy) => {
                let filename = u.path().rsplit('/').next().unwrap_or_default().to_owned();
                (u.to_string(), filename)
            }
            Err(url::ParseError::RelativeUrlWithoutBase) if legacy && url.is_none() => (
                path.to_owned(),
                path.rsplit('/').next().unwrap_or_default().to_owned(),
            ),
            _ => continue,
        };
        if !valid_file(&filename) {
            continue;
        }
        if !keys.insert(key) {
            return Err(DuplicateKey);
        }
        // Correct only these exact stale paths in the bundled upstream index.
        let ver = if official
            && file == format!("{key}.js")
            && url
                .as_ref()
                .and_then(|u| u.join(file).ok())
                .is_some_and(|u| u.as_str() == address)
        {
            match (key, ver) {
                ("ehentai", "1.1.8") | ("lanraragi", "1.1.0") => "1.2.0",
                ("manwaba", "1.0.2") => "1.0.3",
                _ => ver,
            }
        } else {
            ver
        };
        rows.push(SourceCatalogRow {
            name: name.into(),
            key: key.into(),
            version: ver.into(),
            file_name: filename,
            url: address,
        });
    }
    if !legacy && rows.is_empty() {
        return Err(InvalidSource);
    }
    Ok(rows)
}

/// Browser data can only return to the original HTTPS origin. The native
/// view also compares the URL it captured with the one the script approved.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_web_allowed(website: String, current: String, captured: Option<String>) -> bool {
    let origin = |s: &str| {
        if s.len() > 8192 || s.contains(['\\', '\n', '\r', '\t']) {
            return None;
        }
        Url::parse(s)
            .ok()
            .filter(|u| u.scheme() == "https" && valid_url(u, true))
            .map(|u| u.origin())
    };
    let Some(expected) = origin(&website) else {
        return false;
    };
    origin(&current).as_ref() == Some(&expected)
        && captured.is_none_or(|s| origin(&s).as_ref() == Some(&expected))
}
