use revenera_core::{legacy_position, native_backup_plan};

fn strings(names: &[&str]) -> Vec<String> {
    names.iter().map(|s| s.to_string()).collect()
}

#[test]
fn flutter_165_and_pica_positions_keep_their_original_numbering() {
    let mark = legacy_position(
        Some(2),
        Some(4),
        Some(1),
        Some("1-2".into()),
        Some(21),
        None,
        false,
    )
    .unwrap();
    assert_eq!(
        (mark.ep, mark.page, mark.group, mark.total),
        (2, 4, Some(1), Some(21))
    );
    assert_eq!(mark.read, "1-2");
    assert!(!mark.metadata_only);
    let mark = legacy_position(
        Some(8),
        Some(3),
        Some(0),
        None,
        Some(0),
        Some("p/8".into()),
        true,
    )
    .unwrap();
    assert_eq!(
        (mark.ep, mark.page, mark.group, mark.total),
        (8, 3, None, None)
    );
    assert_eq!(mark.eid.as_deref(), Some("p/8"));
    assert_eq!(mark.read, "8");
}

#[test]
fn absent_position_and_explicit_first_page_are_different() {
    let empty = legacy_position(None, None, None, None, None, None, false).unwrap();
    assert!(empty.metadata_only);
    assert_eq!((empty.ep, empty.page, empty.read.as_str()), (1, 1, ""));
    for mark in [
        legacy_position(Some(1), Some(1), None, None, None, None, false),
        legacy_position(None, None, None, None, None, Some("x".into()), false),
        legacy_position(None, None, Some(1), None, None, None, false),
    ] {
        assert!(!mark.unwrap().metadata_only);
    }
    assert!(legacy_position(Some(1 << 32), Some(1), None, None, None, None, false).is_none());
    assert!(legacy_position(Some(1), Some(1 << 32), None, None, None, None, false).is_none());
}

#[test]
fn rollback_uses_the_original_tables_and_source_names() {
    let plan = native_backup_plan(
        None,
        strings(&["history", "other", "cookies"]),
        false,
        strings(&["b.data", "a.js", "c.js"]),
        strings(&["b.data", "c.js", "untouched.js"]),
    )
    .unwrap();
    assert_eq!(plan.tables, ["history", "cookies"]);
    assert_eq!(plan.replace, ["b.data", "c.js"]);
    assert_eq!(plan.add, ["a.js"]);
    assert!(
        native_backup_plan(None, strings(&["favorite_items"]), false, vec![], vec![]).is_none()
    );
    for files in [
        strings(&["../user.js"]),
        strings(&["a.js", "a.js"]),
        strings(&["test.txt"]),
    ] {
        assert!(native_backup_plan(None, vec![], false, files, vec![]).is_none());
    }
}

#[test]
fn remote_never_changes_device_credentials_or_unsupported_tables() {
    let all = strings(&[
        "history",
        "image_favorite_comics",
        "image_favorite_items",
        "favorite_folders",
        "favorite_items",
        "cookies",
        "download_tasks",
    ]);
    let plan = native_backup_plan(
        Some(1),
        all.clone(),
        true,
        strings(&["a.js", "b.data"]),
        vec![],
    )
    .unwrap();
    assert_eq!(plan.tables, all[..5]);
    assert_eq!(plan.add, ["a.js"]);
    assert!(native_backup_plan(Some(2), all, false, vec![], vec![]).is_none());
    assert!(native_backup_plan(Some(1), strings(&["history"]), false, vec![], vec![]).is_none());
}

#[test]
fn legacy_sources_require_an_unambiguous_match() {
    use revenera_core::legacy_source;
    let catalog = strings(&["jm", "hitomi", "wnacg", "picacg", "nhentai"]);
    assert_eq!(
        legacy_source(769844263, false, true, catalog).as_deref(),
        Some("jm")
    );
    assert_eq!(
        legacy_source(0, false, true, vec![]).as_deref(),
        Some("local")
    );
    assert_eq!(
        legacy_source(0, true, true, vec![]).as_deref(),
        Some("picacg")
    );
    assert_eq!(
        legacy_source(5, true, true, vec![]).as_deref(),
        Some("nhentai")
    );
    assert_eq!(
        legacy_source(6, true, false, vec![]).as_deref(),
        Some("nhentai")
    );
    assert!(legacy_source(5, true, false, vec![]).is_none());
    assert!(legacy_source(
        237771243,
        false,
        false,
        strings(&["sample_49648", "sample_86400"])
    )
    .is_none());
}

#[test]
fn native_v1_restores_history_before_optional_chapter_progress() {
    let old = strings(&[
        "history",
        "image_favorite_comics",
        "image_favorite_items",
        "favorite_folders",
        "favorite_items",
    ]);
    let plan = |tables| {
        native_backup_plan(Some(1), tables, false, vec![], vec![])
            .unwrap()
            .tables
    };
    assert_eq!(plan(old.clone()), old);
    let mut new = old;
    new.push("chapter_progress".into());
    assert_eq!(&plan(new)[..2], ["history", "chapter_progress"]);
    assert!(
        native_backup_plan(None, strings(&["chapter_progress"]), false, vec![], vec![]).is_none()
    );
    let rollback = native_backup_plan(
        None,
        strings(&["chapter_progress", "history"]),
        false,
        vec![],
        vec![],
    )
    .unwrap();
    assert_eq!(rollback.tables, ["history", "chapter_progress"]);
}
