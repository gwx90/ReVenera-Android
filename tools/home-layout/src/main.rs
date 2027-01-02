//! Host-side comparison only. No Android bindings or access to device storage.
use revenera_core::{register_layout, resolve_layout, LayoutCandidate, LayoutConfig, LayoutEntry};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::io::{self, BufRead, Write};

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
    order: Vec<String>,
    hidden: BTreeSet<String>,
    visible_ids: Vec<String>,
    addable_ids: Vec<String>,
    can_save: bool,
}

fn resolve(Input { modules, config }: Input) -> Output {
    let candidates = modules
        .iter()
        .map(|module| LayoutCandidate {
            id: module.id.clone(),
            api_version: module.api_version,
            default_order: module.default_order,
            built_in: module.built_in,
        })
        .collect();
    let registered: Vec<usize> = register_layout(candidates)
        .registered
        .into_iter()
        .map(|i| i as usize)
        .collect();
    let entries: Vec<_> = registered
        .iter()
        .map(|&i| LayoutEntry {
            id: modules[i].id.clone(),
            hidden_by_default: !modules[i].built_in,
        })
        .collect();
    let layout = resolve_layout(
        entries,
        Some(LayoutConfig {
            schema_version: config.schema_version,
            ordered_ids: config.ordered_ids,
            hidden_ids: config.hidden_ids,
            is_customized: config.is_customized,
        }),
    )
    .expect("register returned an invalid catalog");
    Output {
        registered,
        order: layout.order,
        hidden: layout.hidden.into_iter().collect(),
        visible_ids: layout.visible_ids,
        addable_ids: layout.addable_ids,
        can_save: layout.can_save,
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
