//! Select source metadata before any login or feed callback and build a
//! bounded plan. The native host only performs the requested I/O and caching.
use crate::rules::{blank, folded, shuffle};
use sha2::{Digest, Sha256};
use std::collections::HashSet;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, serde::Serialize)]
pub struct DailyConfig {
    pub enabled: bool,
    pub sources: Vec<String>,
    pub tags: Vec<String>,
    pub pages: Vec<String>,
    pub search: Option<Vec<String>>,
    pub language: String,
    pub filter: String,
    pub day: i32,
    pub seed: i32,
}
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, serde::Serialize)]
pub struct DailyOrigin {
    pub key: String,
    pub version: String,
    pub digest: String,
    pub logged: Option<bool>,
}
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct DailyEndpoint {
    pub key: String,
    pub channels: Vec<i32>,
    pub titles: Vec<String>,
    pub categories: Vec<String>,
    pub searchable: bool,
}
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DailyRequest {
    pub source: i32,
    pub explore: Option<i32>,
    pub tag: Option<i32>,
    pub category: Option<i32>,
}

impl DailyConfig {
    fn accepts(&self, key: &str) -> bool {
        self.enabled
            && !blank(key)
            && key != "local"
            && (self.sources.is_empty() || self.sources.iter().any(|s| s == key))
    }
    fn seed(&self, batch: i32) -> i32 {
        self.seed ^ self.day.wrapping_mul(0x045d9f3b) ^ batch.wrapping_mul(0x6d2b79f5)
    }
}
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_sources(
    installed: Vec<String>,
    disabled: Vec<String>,
    prefs: DailyConfig,
) -> Vec<i32> {
    let mut seen: HashSet<_> = disabled.iter().collect();
    installed
        .iter()
        .enumerate()
        .filter_map(|(i, key)| (prefs.accepts(key) && seen.insert(key)).then_some(i as i32))
        .collect()
}

// The batch is stored beside the cached snapshot. Blocked words, history
// and downloads are re-applied on cache reads and never sent to providers.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_cache_key(prefs: DailyConfig, sources: Vec<DailyOrigin>) -> String {
    let bytes = serde_json::to_vec(&("revenera.daily.v2", prefs, sources))
        .expect("serializable preferences");
    format!("{:x}", Sha256::digest(bytes))
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_requests(
    endpoints: Vec<DailyEndpoint>,
    prefs: DailyConfig,
    batch: i32,
) -> Vec<DailyRequest> {
    if batch < 0 || !prefs.enabled {
        return vec![];
    }
    let mut sources: Vec<_> = endpoints
        .iter()
        .enumerate()
        .filter_map(|(i, e)| prefs.accepts(&e.key).then_some(i))
        .collect();
    shuffle(&mut sources, prefs.seed(batch));
    let mut jobs = vec![];
    if prefs.tags.is_empty() {
        for i in sources {
            let endpoint = &endpoints[i];
            let enabled = endpoint
                .channels
                .iter()
                .zip(&endpoint.titles)
                .enumerate()
                .filter(|(_, (index, title))| {
                    prefs.pages.is_empty()
                        || prefs.pages.contains(title)
                        || prefs.pages.contains(&format!("{}#{}", endpoint.key, index))
                });
            for (page, _) in enabled.take(if prefs.pages.is_empty() { 1 } else { 2 }) {
                jobs.push(DailyRequest {
                    source: i as i32,
                    explore: Some(page as i32),
                    tag: None,
                    category: None,
                });
                if jobs.len() == 6 {
                    return jobs;
                }
            }
        }
    } else {
        let mut tags: Vec<_> = (0..prefs.tags.len()).collect();
        shuffle(&mut tags, prefs.seed(batch).wrapping_add(1));
        let mut rest = vec![];
        for t in tags {
            let label = folded(&prefs.tags[t]);
            let request = |i: usize, category| DailyRequest {
                source: i as i32,
                explore: None,
                tag: Some(t as i32),
                category,
            };
            let mut matches: Vec<_> = sources
                .iter()
                .filter_map(|&i| {
                    endpoints[i]
                        .categories
                        .iter()
                        .position(|s| folded(s.trim()) == label)
                        .map(|j| request(i, Some(j as i32)))
                })
                .take(6)
                .collect();
            if matches.is_empty() {
                matches.extend(
                    sources
                        .iter()
                        .filter(|&&i| {
                            endpoints[i].searchable
                                && prefs
                                    .search
                                    .as_ref()
                                    .is_none_or(|keys| keys.contains(&endpoints[i].key))
                        })
                        .take(6)
                        .map(|&i| request(i, None)),
                );
            }
            // Give every selected tag a first request before another source
            // is queried for the same tag.
            let mut it = matches.into_iter();
            if let Some(first) = it.next() {
                jobs.push(first);
            }
            if jobs.len() == 6 {
                return jobs;
            }
            rest.extend(it.take(6 - rest.len()));
        }
        jobs.extend(rest.into_iter().take(6 - jobs.len()));
    }
    jobs
}

/// Avoid marshalling an arbitrarily large provider page. Keep short pages in
/// provider order and advance a deterministic window on longer pages.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn daily_sample(count: i32, day: i32, seed: i32, batch: i32) -> Vec<i32> {
    if count <= 0 || batch < 0 {
        return vec![];
    }
    let count = i64::from(count);
    let start = if count <= 24 {
        0
    } else {
        (i64::from(day) + i64::from(seed) + i64::from(batch) * 10).rem_euclid(count)
    };
    (0..count.min(24))
        .map(|offset| ((start + offset) % count) as i32)
        .collect()
}
