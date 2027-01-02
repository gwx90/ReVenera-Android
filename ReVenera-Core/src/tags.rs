//! Android tag translations and bilingual completion. Preserve asset order
//! for ties and retain the original namespace and key for script callbacks.
use serde::de::{MapAccess, Visitor};
use serde::{Deserialize, Deserializer};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::Arc;

const GENERAL: &[&str] = &[
    "male",
    "female",
    "language",
    "parody",
    "character",
    "other",
    "mixed",
];
const SEARCH: &[&str] = &[
    "female",
    "male",
    "parody",
    "character",
    "other",
    "mixed",
    "language",
    "artist",
    "group",
    "cosplayer",
];
const NAMESPACES: &[&str] = &[
    "male",
    "female",
    "mixed",
    "other",
    "parody",
    "character",
    "group",
    "cosplayer",
    "reclass",
    "language",
];

// Local ordered parsing avoids changing the canonical JSON representation
// used by the rest of the crate for archives and backups.
struct Ordered<T>(Vec<(String, T)>);

impl<'de, T: Deserialize<'de>> Deserialize<'de> for Ordered<T> {
    fn deserialize<D: Deserializer<'de>>(source: D) -> Result<Self, D::Error> {
        struct Entries<T>(std::marker::PhantomData<T>);
        impl<'de, T: Deserialize<'de>> Visitor<'de> for Entries<T> {
            type Value = Ordered<T>;
            fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str("a tag table")
            }
            fn visit_map<M: MapAccess<'de>>(self, mut map: M) -> Result<Self::Value, M::Error> {
                let mut entries = vec![];
                while let Some(entry) = map.next_entry()? {
                    entries.push(entry);
                }
                Ok(Ordered(entries))
            }
        }
        source.deserialize_map(Entries(std::marker::PhantomData))
    }
}

fn alias(input: &str) -> &str {
    match input {
        "languages" => "language",
        "artists" => "artist",
        "characters" => "character",
        "groups" => "group",
        "cosplayers" => "cosplayer",
        "parodies" => "parody",
        "tags" => "tag",
        "categories" => "category",
        "authors" => "author",
        _ => input,
    }
}

fn heading(category: &str, traditional: bool) -> Option<&'static str> {
    let (cn, tw) = match alias(&category.to_lowercase()) {
        "language" => ("语言", "語言"),
        "artist" => ("画师", "畫師"),
        "male" => ("男性", "男性"),
        "female" => ("女性", "女性"),
        "mixed" => ("混合", "混合"),
        "other" => ("其它", "其他"),
        "parody" => ("原作", "原作"),
        "character" => ("角色", "角色"),
        "group" => ("团队", "團隊"),
        "cosplayer" => ("Coser", "Coser"),
        "reclass" => ("重新分类", "重新分類"),
        "tag" => ("标签", "標籤"),
        "category" => ("分类", "分類"),
        "author" => ("作者", "作者"),
        "status" => ("状态", "狀態"),
        "time" => ("时间", "時間"),
        _ => return None,
    };
    Some(if traditional { tw } else { cn })
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_tag_category(category: String, traditional: bool) -> String {
    heading(&category, traditional).map_or(category, str::to_owned)
}

#[derive(Clone, Debug, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct SourceTag {
    pub namespace: String,
    pub key: String,
    pub translation: String,
}

struct Table {
    name: String,
    alias: String,
    rows: Vec<Entry>,
    index: HashMap<String, usize>,
}

struct Entry {
    key: String,
    translation: String,
    normalized: String,
}

impl Table {
    fn get(&self, key: &str) -> Option<&str> {
        self.index
            .get(key)
            .map(|&i| self.rows[i].translation.as_str())
    }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Object))]
pub struct TagDictionary {
    tables: Vec<Table>,
    categories: HashMap<String, String>,
    traditional: bool,
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn tag_dictionary(raw_json: String, traditional: bool) -> Option<Arc<TagDictionary>> {
    #[derive(Deserialize)]
    #[serde(untagged)]
    enum Group {
        Table(Ordered<Value>),
        Other(serde::de::IgnoredAny),
    }
    let groups: Ordered<Group> = serde_json::from_str(&raw_json).ok()?;
    let mut tables = vec![];
    let mut categories = HashMap::new();
    for (name, group) in groups.0 {
        let Group::Table(entries) = group else {
            continue;
        };
        let mut index = HashMap::new();
        let mut rows = vec![];
        let headers = name.eq_ignore_ascii_case("rows");
        for (key, value) in entries.0 {
            let Value::String(translation) = value else {
                continue;
            };
            if key.trim().is_empty() || translation.trim().is_empty() {
                continue;
            }
            if headers {
                categories.insert(key.to_lowercase(), translation);
            } else {
                let normalized = format!("{key}\0{translation}").to_lowercase();
                let i = *index.entry(key.clone()).or_insert(rows.len());
                let row = Entry {
                    key,
                    translation,
                    normalized,
                };
                if i == rows.len() {
                    rows.push(row)
                } else {
                    rows[i] = row;
                }
            }
        }
        if !headers {
            tables.push(Table {
                alias: alias(&name.to_lowercase()).into(),
                name,
                rows,
                index,
            });
        }
    }
    Some(Arc::new(TagDictionary {
        tables,
        categories,
        traditional,
    }))
}

impl TagDictionary {
    fn table(&self, namespace: &str) -> Option<&Table> {
        let name = namespace.to_lowercase();
        self.tables.iter().find(|t| t.alias == alias(&name))
    }

    fn general(&self, text: &str) -> Option<&str> {
        GENERAL.iter().find_map(|name| self.table(name)?.get(text))
    }

    fn in_table(&self, input: &str, table: Option<&Table>) -> String {
        let original = input.to_lowercase();
        let stem = original
            .strip_suffix('s')
            .filter(|s| !s.is_empty() && original != "reclass");
        table
            .and_then(|t| t.get(&original).or_else(|| t.get(stem?)))
            .or_else(|| self.general(&original))
            .map(str::to_owned)
            .unwrap_or(original)
    }

    fn collect(
        &self,
        needle: &str,
        tables: &[&Table],
        mode: Match,
        result: &mut Vec<SourceTag>,
        limit: usize,
    ) {
        if needle.trim().is_empty() || needle.contains('\0') || limit <= result.len() {
            return;
        }
        let query = needle.to_lowercase();
        for table in tables {
            for row in &table.rows {
                if !row.normalized.contains(&query) {
                    continue;
                }
                let prefix = row.normalized.split('\0').any(|v| v.starts_with(&query));
                if matches!(mode, Match::Prefix) && !prefix
                    || matches!(mode, Match::Interior) && prefix
                {
                    continue;
                }
                result.push(SourceTag {
                    namespace: table.name.clone(),
                    key: row.key.clone(),
                    translation: row.translation.clone(),
                });
                if result.len() == limit {
                    return;
                }
            }
        }
    }
}

enum Match {
    Prefix,
    Interior,
    Any,
}

#[cfg_attr(feature = "ffi", uniffi::export)]
impl TagDictionary {
    pub fn has_tags(&self) -> bool {
        self.tables.iter().any(|t| !t.rows.is_empty())
    }
    pub fn namespaces(&self) -> Vec<String> {
        self.tables.iter().map(|t| t.name.clone()).collect()
    }
    pub fn translation_namespaces(&self) -> Vec<String> {
        NAMESPACES.iter().map(|s| s.to_string()).collect()
    }
    pub fn category_labels(&self) -> HashMap<String, String> {
        self.categories.clone()
    }
    pub fn namespace_table(&self, namespace: String) -> HashMap<String, String> {
        self.table(&namespace)
            .into_iter()
            .flat_map(|t| &t.rows)
            .map(|r| (r.key.clone(), r.translation.clone()))
            .collect()
    }
    pub fn category(&self, category: String) -> String {
        heading(&category, self.traditional)
            .or_else(|| {
                self.categories
                    .get(&category.to_lowercase())
                    .map(String::as_str)
            })
            .map(str::to_owned)
            .unwrap_or(category)
    }
    pub fn translate(&self, tag: String) -> String {
        if tag.contains('|') {
            return tag
                .split('|')
                .take(2)
                .find_map(|key| self.general(key.trim()))
                .map(str::to_owned)
                .unwrap_or(tag);
        }
        if let Some((namespace, raw)) = tag.split_once(':') {
            if let Some(table) = self.table(namespace) {
                return self.in_table(raw.split(':').next().unwrap_or_default(), Some(table));
            }
            return tag;
        }
        self.general(&tag).map(str::to_owned).unwrap_or(tag)
    }
    pub fn translate_in(&self, text: String, namespace: String) -> String {
        self.in_table(&text, self.table(&namespace))
    }
    pub fn lookup(
        &self,
        term: String,
        namespace: Option<String>,
        limit: i32,
        prefix_only: bool,
    ) -> Vec<SourceTag> {
        let tables = match namespace {
            Some(name) => self.table(&name).into_iter().collect::<Vec<_>>(),
            None => self.tables.iter().collect(),
        };
        let mut hits = vec![];
        self.collect(
            &term,
            &tables,
            if prefix_only {
                Match::Prefix
            } else {
                Match::Any
            },
            &mut hits,
            limit.max(0) as usize,
        );
        hits
    }
    /// First take at most 100 prefixes, then fill up to 200 with infix
    /// matches. Namespaces that share a translation are still distinct.
    pub fn matches(&self, token: String) -> Vec<SourceTag> {
        let (namespace, term) = token.split_once(':').unwrap_or(("", &token));
        let tables: Vec<_> = SEARCH
            .iter()
            .filter(|name| namespace.is_empty() || name.eq_ignore_ascii_case(namespace))
            .filter_map(|name| self.table(name))
            .collect();
        let mut hits = vec![];
        self.collect(term, &tables, Match::Prefix, &mut hits, 100);
        self.collect(term, &tables, Match::Interior, &mut hits, 200);
        hits
    }
}

#[cfg(feature = "shelf")]
pub(crate) fn built_in(traditional: bool) -> &'static TagDictionary {
    use std::sync::OnceLock;
    static CN: OnceLock<Arc<TagDictionary>> = OnceLock::new();
    static TW: OnceLock<Arc<TagDictionary>> = OnceLock::new();
    let (cache, data) = if traditional {
        (
            &TW,
            include_str!("../../core/common/src/main/assets/tags_tw.json"),
        )
    } else {
        (
            &CN,
            include_str!("../../core/common/src/main/assets/tags.json"),
        )
    };
    cache.get_or_init(|| tag_dictionary(data.to_owned(), traditional).expect("verified tag asset"))
}

/// Preserve preceding search terms, and quote only a multiword tag key.
/// Raw identity survives translation and remains available to the source.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn source_tag_query(
    query: String,
    namespace: String,
    key: String,
    replacement: Option<String>,
) -> String {
    let prefix = query.rfind(' ').map_or("", |last| &query[..=last]);
    let token = replacement.unwrap_or_else(|| {
        if namespace.is_empty() {
            key
        } else if key.contains(' ') {
            format!("{namespace}:'{key}'")
        } else {
            format!("{namespace}:{key}")
        }
    });
    format!("{prefix}{token}")
}

#[cfg(feature = "shelf")]
impl TagDictionary {
    /// A selection is valid only for an active dictionary key. Splitting on
    /// the last space alone would lose multiword keys inside quotes.
    pub(crate) fn selection<'a>(&self, keyword: &'a str) -> Option<(&'a str, &'a str, &'a str)> {
        let mut offsets = keyword
            .match_indices(' ')
            .map(|(i, _)| i + 1)
            .rev()
            .chain(std::iter::once(0));
        offsets.find_map(|start| {
            let (namespace, raw) = keyword[start..].split_once(':')?;
            if !SEARCH.contains(&namespace) {
                return None;
            }
            let key = raw
                .strip_prefix('\'')
                .and_then(|s| s.strip_suffix('\''))
                .unwrap_or(raw);
            self.table(namespace)?.get(key)?;
            Some((&keyword[..start], namespace, key))
        })
    }
}
