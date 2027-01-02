use revenera_core::{browse_jump, browse_page, browse_request};
use serde_json::json;

#[test]
fn jumps_keep_slot_positions_and_opaque_parameters() {
    let jump = browse_jump(
        json!({"page":"category","attributes":{
        "category":"山","param":"c@004","options":["new",null,"5"]}})
        .to_string(),
        "".into(),
    );
    assert!(jump.category);
    assert_eq!(jump.keyword, "山");
    assert_eq!(jump.param.as_deref(), Some("c@004"));
    assert_eq!(jump.options, ["new", "", "5"]);
    let old = browse_jump(json!("category:山@c@004").to_string(), "".into());
    assert_eq!(old.param, jump.param);
    assert_eq!(old.keyword, jump.keyword);
    let legacy = browse_jump(
        json!({"action":"search","keyword":"风","options":[null, 42]}).to_string(),
        "".into(),
    );
    assert!(!legacy.category);
    assert_eq!(legacy.keyword, "风");
    assert_eq!(legacy.options, ["", "42"]);
    assert_eq!(
        browse_jump("null".into(), "作者:林".into()).keyword,
        "作者:林"
    );
}

#[test]
fn all_loaders_validate_their_own_continuation_before_calling_the_source() {
    let plan = |kind: &str, channel: &str, paged, page, cursor: Option<&str>| {
        browse_request(
            kind.into(),
            channel.into(),
            paged,
            page,
            cursor.map(str::to_owned),
        )
    };
    assert_eq!(
        plan("search", "", true, 1, None).as_deref(),
        Some("search.loadNext")
    );
    assert_eq!(
        plan("rank", "daily", true, 2, Some(" 2:+/风 ")).as_deref(),
        Some("categoryComics.ranking.loadWithNext")
    );
    assert_eq!(
        plan("category", "A", false, 1, None).as_deref(),
        Some("categoryComics.load")
    );
    assert_eq!(
        plan("discover", "1", false, 2, None).as_deref(),
        Some("explore[1].load")
    );
    assert_eq!(
        plan("discover", "1", true, 1, None).as_deref(),
        Some("explore[1].loadNext")
    );
    for (kind, channel) in [("search", ""), ("rank", "day"), ("discover", "0")] {
        assert_eq!(plan(kind, channel, false, 0, None), None);
        assert_eq!(plan(kind, channel, false, 2, Some("x")), None);
        assert_eq!(plan(kind, channel, true, 1, Some("x")), None);
        assert_eq!(plan(kind, channel, true, 2, None), None);
        assert_eq!(plan(kind, channel, true, 2, Some(" ")), None);
        assert_eq!(plan(kind, channel, true, 2, Some(&"a".repeat(16385))), None);
    }
    assert_eq!(plan("category", "A", true, 1, None), None);
    assert_eq!(plan("rank", " ", false, 1, None), None);
    assert_eq!(plan("discover", "-1", false, 1, None), None);
    assert_eq!(plan("account.login", "", false, 1, None), None);
}

#[test]
fn next_page_is_stable_across_partial_failures_and_stops_cursor_cycles() {
    let retry = || {
        browse_page(
            true,
            2,
            Some("A".into()),
            Some(" B ".into()),
            vec!["A".into()],
            None,
            true,
        )
    };
    let current = retry();
    assert_eq!(retry(), current);
    assert_eq!(current.next.as_deref(), Some(" B "));
    assert!(current.more);
    for next in ["", "  ", " B ", "A"] {
        let end = browse_page(
            true,
            3,
            current.next.clone(),
            Some(next.into()),
            vec!["A".into()],
            None,
            true,
        );
        assert!(!end.more);
        assert_eq!(end.next, None);
    }
    let end = browse_page(
        false,
        2,
        None,
        Some("ignored".into()),
        vec![],
        Some(2),
        true,
    );
    assert!(!end.more);
    assert_eq!(end.next, None);
    assert!(!browse_page(false, 3, None, None, vec![], None, false).more);
    assert!(!browse_page(false, i32::MAX, None, None, vec![], None, true).more);
}

#[test]
fn static_and_loaded_categories_keep_the_original_parameter_index() {
    use revenera_core::source_category_items;
    let raw = r#"{"name":"group","categories":["A",null,"B",{"label":"C","target":"category:name@p"}],"categoryParams":[null,"wrong","right"]}"#;
    let fixed = source_category_items(raw.into(), false);
    assert_eq!(fixed.len(), 3);
    assert_eq!(
        fixed[1].target.as_ref().unwrap().param.as_deref(),
        Some("right")
    );
    let dynamic = source_category_items(raw.into(), true);
    assert_eq!(dynamic[0].target, None);
    assert_eq!(dynamic[2].target.as_ref().unwrap().keyword, "name");
    let ns = source_category_items(
        r#"{"name":"genre","itemType":"search_with_namespace","categories":["sea"]}"#.into(),
        false,
    );
    assert_eq!(ns[0].target.as_ref().unwrap().keyword, "genre:sea");
}
