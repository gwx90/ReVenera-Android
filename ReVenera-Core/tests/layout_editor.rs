use revenera_core::*;

fn snapshot() -> LayoutConfig {
    LayoutConfig {
        schema_version: 1,
        ordered_ids: vec!["a".into(), "旧模块".into(), "b".into()],
        hidden_ids: vec!["旧模块".into()],
        is_customized: true,
    }
}

#[test]
fn exact_snapshot_rejects_unknown_duplicates_and_future_data() {
    let ids = snapshot().ordered_ids;
    assert!(layout_valid(snapshot(), ids.clone()));
    assert!(!layout_valid(
        snapshot(),
        vec!["a".into(), "a".into(), "b".into()]
    ));
    for name in ["unknown", "旧模块"] {
        let mut config = snapshot();
        config.hidden_ids.push(name.into());
        assert!(!layout_valid(config, ids.clone()));
    }
    let mut future = snapshot();
    future.schema_version = 2;
    assert!(!layout_valid(future, ids.clone()));
    let mut future = snapshot();
    future.schema_version = 2;
    let unchanged = edit_layout(
        future,
        ids.clone(),
        ids,
        LayoutChange::Remove,
        "a".into(),
        "".into(),
    );
    assert_eq!(unchanged.ordered_ids, snapshot().ordered_ids);
    assert!(!layout_can_add(unchanged, "x".into(), true));
}

#[test]
fn move_copy_hide_and_delete_are_instance_scoped() {
    let apply = |config: LayoutConfig, change, id: &str, target: &str| {
        edit_layout(
            config,
            vec!["a".into(), "b".into(), "b2".into()],
            vec!["b".into(), "b2".into()],
            change,
            id.into(),
            target.into(),
        )
    };
    use LayoutChange::*;
    let moved = apply(snapshot(), Move, "a", "b");
    assert_eq!(moved.ordered_ids, ["b", "旧模块", "a"]);
    let copied = apply(moved, Copy, "b", "b2");
    let hidden = apply(copied, Hide, "b", "");
    assert_eq!(hidden.hidden_ids, ["旧模块", "b"]);
    let denied = apply(hidden, Copy, "b", "b3");
    let denied = apply(denied, Remove, "a", "");
    let shown = apply(denied, Show, "b", "");
    let removed = apply(shown, Remove, "b2", "");
    let added = apply(removed, Add, "c", "");
    assert_eq!(added.ordered_ids, ["b", "旧模块", "a", "c"]);
    assert_eq!(added.hidden_ids, ["旧模块"]);
}

#[test]
fn every_slot_counts_towards_capacity() {
    let full = || LayoutConfig {
        ordered_ids: (0..layout_limit()).map(|n| n.to_string()).collect(),
        hidden_ids: vec!["1".into()],
        ..snapshot()
    };
    assert!(!layout_can_add(full(), "extra".into(), true));
    assert!(!layout_can_add(snapshot(), "a".into(), false));
    assert!(layout_can_add(snapshot(), "a".into(), true));
    let unchanged = edit_layout(
        full(),
        vec![],
        vec![],
        LayoutChange::Add,
        "extra".into(),
        "".into(),
    );
    assert_eq!(unchanged.ordered_ids, full().ordered_ids);
}
