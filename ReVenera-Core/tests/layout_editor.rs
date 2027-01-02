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
    assert_eq!(layout_limit(), 128);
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

fn packages() -> LayoutSlots {
    let order = vec![
        "core.one".to_string(),
        "org.extra".into(),
        "org.picker".into(),
    ];
    LayoutSlots {
        order: order.clone(),
        hidden: vec!["org.picker".into()],
        can_save: true,
        available: order,
        hidden_by_default: vec!["org.extra".into(), "org.picker".into()],
        copies: Default::default(),
        packages: vec!["org.extra".into(), "org.picker".into()],
        unplaced: vec!["org.picker".into()],
    }
}

#[test]
fn package_picker_counts_only_placed_instances_and_retains_independent_copies() {
    let slot = format!("@local.copy_2_{}", "a".repeat(32));
    let copy = |s| edit_slots(s, LayoutChange::Copy, "org.extra".into(), slot.clone());
    let mut full = packages();
    full.order
        .extend((0..MAX_LAYOUT_INSTANCES - 3).map(|i| format!("offline.{i}")));
    let choice = layout_choices(copy(full), vec![]);
    assert_eq!(choice.placement.ordered_ids.len(), MAX_LAYOUT_INSTANCES);
    assert_eq!(choice.blocked_ids, ["org.picker"]);
    assert!(choice.duplicable_ids.is_empty());
    let removed = edit_slots(
        copy(packages()),
        LayoutChange::Remove,
        "org.extra".into(),
        "".into(),
    );
    let choice = layout_choices(removed, vec![]);
    assert_eq!(choice.visible_ids, ["core.one", &slot]);
    assert_eq!(choice.visible_ids, choice.placement.ordered_ids);
    assert_eq!(choice.addable_ids, ["org.picker", "org.extra"]);
    let mut saved = copy(packages());
    saved.order.insert(0, "已卸载".into());
    let reset = layout_choices(reset_slots(saved), vec!["core.one".into()]);
    assert_eq!(reset.placement.ordered_ids, ["已卸载", "core.one"]);
    assert_eq!(reset.placement.hidden_ids, ["已卸载"]);
    assert_eq!(reset.visible_ids, ["core.one"]);
}

#[test]
fn duplicate_trusted_implementations_are_ambiguous_and_invalid_candidates_never_win() {
    let candidate = |id: &str, api_version, built_in| LayoutCandidate {
        id: id.into(),
        api_version,
        default_order: None,
        built_in,
    };
    let registry = register_layout(vec![
        candidate("one.item", 1, true),
        candidate("one.item", 1, true),
        candidate("one.item", 1, false),
        candidate("two.item", 1, false),
        candidate("two.item", 3, true),
        candidate("bad id", 1, true),
        candidate("three.item", 1, false),
        candidate("three.item", 1, true),
    ]);
    assert_eq!(registry.registered, [7, 3]);
    use LayoutRejection::*;
    for index in [0, 1, 2, 6] {
        assert_eq!(registry.rejected[&index], DuplicateId);
    }
    assert_eq!(registry.rejected[&4], IncompatibleVersion);
    assert_eq!(registry.rejected[&5], InvalidId);
}

#[test]
fn display_numbers_preserve_the_v2_storage_grammar() {
    let token = "b".repeat(32);
    for number in ["2", "10", "128"] {
        assert_eq!(
            layout_copy_number(format!("@local.copy_{number}_{token}")),
            number.parse().ok()
        );
    }
    for bad in ["1", "129", "02", "+2", "", "-2"] {
        assert_eq!(
            layout_copy_number(format!("@local.copy_{bad}_{token}")),
            None
        );
    }
    for bad in [token.to_uppercase(), token[1..].to_string(), "z".repeat(32)] {
        assert_eq!(layout_copy_number(format!("@local.copy_2_{bad}")), None);
    }
}
