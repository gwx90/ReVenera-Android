use revenera_core::*;

#[test]
fn invalid_defaults_and_duplicate_options_keep_display_and_dispatch_consistent() {
    let rows=source_filters(r#"[{"label":"By","options":["x-A","bad","y-B-C","x-Z"],"default":"\"gone\"","showWhen":["a","b"],"notShowWhen":["a"]},{"options":[]},null]"#.into());
    let [row] = rows.as_slice() else { panic!() };
    assert_eq!(row.value, "x");
    assert_eq!(row.options[0].title, "Z");
    assert_eq!(row.options[1].title, "B-C");
    let visible = |name: &str| {
        source_filter_visible(
            row.show_when.clone(),
            row.not_show_when.clone(),
            name.into(),
        )
    };
    assert!(!visible("a"));
    assert!(visible("b"));
    assert!(!visible("c"));
}

#[test]
fn dynamic_settings_keep_stable_keys_and_require_callable_buttons() {
    let rows=source_settings(r#"[
        {"key":"language","spec":{"type":"select","title":"语言","options":[null,{"value":7,"text":"测试"}]}},
        {"key":"wide","spec":{"type":"switch","default":true}},
        {"key":"code","spec":{"type":"input","validator":"^a"}},
        {"key":"run","spec":{"type":"callback"},"callback":true},
        {"key":"missing","spec":{"type":"callback"}},
        {"key":"empty","spec":{"type":"select","options":[{}]}}
    ]"#.into());
    assert_eq!(rows.len(), 4);
    assert_eq!(rows[0].value, "7");
    assert_eq!(rows[0].options[0].title, "测试");
    assert_eq!(rows[1].value, "true");
    assert_eq!(rows[2].validator.as_deref(), Some("^a"));
    assert_eq!(rows[3].key, "run");
}
