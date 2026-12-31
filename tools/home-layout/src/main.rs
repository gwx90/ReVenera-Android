//! Host-side comparison only. No Android bindings or access to device storage.
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap, HashSet};
use std::io::{self, BufRead, Write};

const LAYOUT_VERSION: i32 = 1;
const MODULE_API: i32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Module {
    id: String,
    #[serde(default = "default_api")]
    api_version: i32,
    default_order: Option<i32>,
    #[serde(default)]
    built_in: bool,
}

fn default_api() -> i32 {
    MODULE_API
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Config {
    schema_version: i32,
    ordered_ids: Vec<String>,
    hidden_ids: Vec<String>,
    is_customized: bool,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Input {
    modules: Vec<Module>,
    config: Config,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Output {
    registered: Vec<usize>,
    #[serde(flatten)]
    layout: Layout,
}

struct Entry {
    id: String,
    hidden_by_default: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Layout {
    order: Vec<String>,
    hidden: BTreeSet<String>,
    visible_ids: Vec<String>,
    addable_ids: Vec<String>,
    can_save: bool,
}

// Preserve the Android v1 ID grammar, including mixed case and leading digits.
fn valid_id(id: &str) -> bool {
    id.contains('.')
        && id.split('.').all(|part| {
            !part.is_empty()
                && part
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
        })
}

fn register(modules: &[Module]) -> Vec<usize> {
    let mut groups: HashMap<&str, Vec<usize>> = HashMap::new();
    for (index, module) in modules.iter().enumerate() {
        if module.api_version == MODULE_API && valid_id(&module.id) {
            groups.entry(&module.id).or_default().push(index);
        }
    }
    let mut winners = Vec::new();
    for group in groups.values() {
        if let [only] = group[..] {
            winners.push(only);
        } else {
            let mut trusted = group.iter().filter(|&&i| modules[i].built_in);
            if let (Some(index), None) = (trusted.next(), trusted.next()) {
                winners.push(*index);
            }
        }
    }
    winners.sort_by_key(|&i| (modules[i].default_order.unwrap_or(i32::MAX), &modules[i].id));
    winners
}

fn resolve(Input { modules, config }: Input) -> Output {
    let registered = register(&modules);
    let entries: Vec<_> = registered
        .iter()
        .map(|&i| Entry {
            id: modules[i].id.clone(),
            hidden_by_default: !modules[i].built_in,
        })
        .collect();
    Output {
        registered,
        layout: resolve_layout(&entries, config),
    }
}

// Same boundary as HomeLayoutResolver: an ordered, validated catalog and a saved record.
fn resolve_layout(entries: &[Entry], config: Config) -> Layout {
    let available: HashSet<_> = entries.iter().map(|e| &e.id).collect();
    let mut order = Vec::new();
    let mut seen = HashSet::new();
    let mut hidden = BTreeSet::new();
    if config.schema_version == LAYOUT_VERSION && config.is_customized {
        // Hidden-only slots are appended in the original input order, even if unavailable.
        for id in config.ordered_ids.iter().chain(&config.hidden_ids) {
            if valid_id(id) && seen.insert(id) {
                order.push(id.clone());
            }
        }
        hidden.extend(
            config
                .hidden_ids
                .iter()
                .filter(|id| seen.contains(id))
                .cloned(),
        );
    }
    let defaults = order.is_empty();
    for entry in entries {
        if !seen.contains(&entry.id) {
            order.push(entry.id.clone());
            if !defaults || entry.hidden_by_default {
                hidden.insert(entry.id.clone());
            }
        }
    }
    let (addable_ids, visible_ids) = order
        .iter()
        .filter(|id| available.contains(id))
        .cloned()
        .partition(|id| hidden.contains(id));
    Layout {
        order,
        hidden,
        visible_ids,
        addable_ids,
        can_save: config.schema_version <= LAYOUT_VERSION,
    }
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut out = io::stdout().lock();
    for line in io::stdin().lock().lines() {
        let input = serde_json::from_str(&line?)?;
        serde_json::to_writer(&mut out, &resolve(input))?;
        writeln!(out)?;
        out.flush()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shared_registration_and_layout_cases() {
        let fixtures = include_str!("../../../protocol/home/layout-v1-cases.json");
        let cases: Vec<serde_json::Value> = serde_json::from_str(fixtures).unwrap();
        assert!(!cases.is_empty());
        for case in cases {
            let input = serde_json::from_value(case["input"].clone()).unwrap();
            let actual = serde_json::to_value(resolve(input)).unwrap();
            assert_eq!(actual, case["expected"], "{}", case["name"]);
        }
    }
}
