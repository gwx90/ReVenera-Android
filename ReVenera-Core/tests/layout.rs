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
fn rejects_bad_catalogs_with_the_offending_id_and_index() {
    assert!(matches!(resolve_layout(vec![entry("中文", false)], None),
        Err(LayoutError::InvalidId { index: 0, id }) if id == "中文"));
    assert!(
        matches!(resolve_layout(vec![entry("test.a", true), entry("test.a", false)], None),
        Err(LayoutError::DuplicateId { index: 1, id }) if id == "test.a")
    );
}
