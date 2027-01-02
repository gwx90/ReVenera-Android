use revenera_core::{resolve_layout, LayoutConfig, LayoutEntry, LayoutError};

fn entry(id: &str, hidden: bool) -> LayoutEntry {
    LayoutEntry {
        id: id.into(),
        hidden_by_default: hidden,
    }
}

#[test]
fn no_saved_layout_uses_defaults_and_new_extensions_are_hidden() {
    let result = resolve_layout(
        vec![entry("home.daily", false), entry("test.extra", true)],
        None,
    )
    .unwrap();
    assert_eq!(result.visible_ids, ["home.daily"]);
    assert_eq!(result.addable_ids, ["test.extra"]);
    assert!(result.can_save);
}

#[test]
fn keeps_missing_slots_and_filters_malformed_saved_ids() {
    let config = LayoutConfig {
        schema_version: 1,
        ordered_ids: vec!["old.book".into(), "中文".into(), "test.extra".into()],
        hidden_ids: vec!["old.book".into(), "saved.hidden".into()],
        is_customized: true,
    };
    let result = resolve_layout(
        vec![entry("home.daily", false), entry("test.extra", true)],
        Some(config),
    )
    .unwrap();
    assert_eq!(
        result.order,
        ["old.book", "test.extra", "saved.hidden", "home.daily"]
    );
    assert_eq!(result.visible_ids, ["test.extra"]);
    assert_eq!(result.addable_ids, ["home.daily"]);
}

#[test]
fn empty_or_invalid_custom_order_restores_editable_defaults() {
    for ordered_ids in [vec![], vec!["".into(), " ".into(), "bad id".into()]] {
        let saved = LayoutConfig {
            schema_version: 1,
            ordered_ids,
            hidden_ids: vec![],
            is_customized: true,
        };
        let layout = resolve_layout(vec![entry("home.daily", false)], Some(saved)).unwrap();
        assert!(layout.can_save);
        assert_eq!(layout.visible_ids, ["home.daily"]);
    }
}

#[test]
fn rejects_bad_catalogs_with_the_offending_id_and_index() {
    assert!(matches!(resolve_layout(vec![entry("中文", false)], None),
        Err(LayoutError::InvalidId { index: 0, id }) if id == "中文"));
    assert!(
        matches!(resolve_layout(vec![entry("test.a", true), entry("test.a", false)], None),
        Err(LayoutError::DuplicateId { index: 1, id }) if id == "test.a")
    );
}

// The Android registry consumes the same inputs through UniFFI. Keep this test
// independent of the platform's storage types and built-in module objects.
#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Module {
    id: String,
    api_version: Option<i32>,
    default_order: Option<i32>,
    #[serde(default)]
    built_in: bool,
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Config {
    schema_version: i32,
    ordered_ids: Vec<String>,
    hidden_ids: Vec<String>,
    is_customized: bool,
}

#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Input {
    modules: Vec<Module>,
    config: Config,
}

#[test]
fn shared_registration_and_layout_cases() {
    use revenera_core::{register_layout, LayoutCandidate};
    use serde_json::{json, Value};
    use std::collections::BTreeSet;

    let fixtures = include_str!("../../protocol/home/layout-v1-cases.json");
    let cases: Vec<Value> = serde_json::from_str(fixtures).unwrap();
    assert_eq!(cases.len(), 14);
    for case in cases {
        let Input { modules, config } = serde_json::from_value(case["input"].clone()).unwrap();
        let candidates = modules
            .iter()
            .map(|m| LayoutCandidate {
                id: m.id.clone(),
                api_version: m.api_version.unwrap_or(1),
                default_order: m.default_order,
                built_in: m.built_in,
            })
            .collect();
        let registered = register_layout(candidates).registered;
        let entries = registered
            .iter()
            .map(|&i| {
                let module = &modules[i as usize];
                entry(&module.id, !module.built_in)
            })
            .collect();
        let saved = LayoutConfig {
            schema_version: config.schema_version,
            ordered_ids: config.ordered_ids,
            hidden_ids: config.hidden_ids,
            is_customized: config.is_customized,
        };
        let layout = resolve_layout(entries, Some(saved)).unwrap();
        let actual = json!({
            "registered": registered,
            "order": layout.order,
            "hidden": layout.hidden.into_iter().collect::<BTreeSet<_>>(),
            "visibleIds": layout.visible_ids,
            "addableIds": layout.addable_ids,
            "canSave": layout.can_save,
        });
        assert_eq!(actual, case["expected"], "{}", case["name"]);
    }
}
