use revenera_core::*;
fn book(source: &str, id: &str) -> RuleBookKey {
    RuleBookKey {
        source_key: source.into(),
        id: id.into(),
    }
}
#[test]
fn folder_validation_and_collision_suffixes_respect_android_utf16_limits() {
    assert_eq!(
        favorite_folder(" 图书 ".into(), None).as_deref(),
        Some("图书")
    );
    for bad in ["", "   ", "b\na", &"🚅".repeat(65)] {
        assert_eq!(favorite_folder(bad.into(), None), None);
    }
    assert_eq!(
        favorite_folder("🚅".repeat(64), Some(0)),
        Some(format!("{}(0)", "🚅".repeat(62)))
    );
}
#[test]
fn read_once_and_insert_once_share_positions_without_merging_sources() {
    for (setting, first) in [
        ("start", true),
        ("first", true),
        ("last", false),
        ("end", false),
    ] {
        assert_eq!(favorite_edge(setting.into(), false), Some(first));
        assert_eq!(favorite_edge(setting.into(), true), None);
    }
    assert_eq!(favorite_edge("none".into(), false), None);
    assert_eq!(favorite_edge("keep".into(), false), None);
    assert_eq!(
        favorite_insertions(
            vec![
                book("x", "1"),
                book("y", "1"),
                book("x", "01"),
                book("y", "1")
            ],
            vec![book("x", "1")]
        ),
        vec![1, 2]
    );
}
#[test]
fn grouped_images_follow_their_own_chapter_through_reordering() {
    let ch = |group: &str, id: &str| ReaderChapter {
        group: group.into(),
        id: id.into(),
        legacy: String::new(),
    };
    let directory = vec![ch("下卷", "e/2"), ch("上卷", "e/2"), ch("上卷", "end")];
    let stored = favorite_episode("e/2".into(), Some("下卷".into()));
    assert_eq!(favorite_source_id(stored.clone()), "e/2");
    assert_eq!(
        favorite_location(directory.clone(), stored.clone(), 2, false),
        Some(FavoriteLocation {
            index: 0,
            group: 1,
            ep: 1
        })
    );
    assert_eq!(
        favorite_location(directory.clone(), "e/2".into(), 2, false),
        None
    );
    assert_eq!(
        favorite_location(directory.clone(), String::new(), 2, false),
        Some(FavoriteLocation {
            index: 1,
            group: 2,
            ep: 1
        })
    );
    assert_eq!(
        favorite_location(directory.clone(), String::new(), 2, true),
        None
    );
    assert_eq!(
        favorite_location(vec![ch("上卷", "e/2")], stored.clone(), 1, false),
        None
    );
    assert_eq!(
        favorite_location(vec![ch("", "45")], String::new(), 45, true),
        Some(FavoriteLocation {
            index: 0,
            group: 0,
            ep: 1
        })
    );
    let key = |id: &str, ep, page| favorite_picture_key(book("y", "01"), id.into(), ep, page);
    assert_eq!(key(&stored, 1, 2), key(&stored, 2, 2));
    assert_ne!(
        key(&stored, 1, 2),
        key(&favorite_episode("e/2".into(), Some("上卷".into())), 1, 2)
    );
    assert_ne!(key("", 1, 2), key("", 2, 2));
    assert_ne!(key("", 1, 2), key("", 1, 1));
    assert_eq!(
        favorite_source_id(favorite_episode(stored.clone(), None)),
        stored
    );
}
#[test]
fn follow_rejects_stale_baselines_and_accepts_newer_remote_revision_same_day() {
    assert_eq!(
        follow_day("2024年2月29日".into(), "更新时间".into()).as_deref(),
        Some("2024-02-29")
    );
    assert_eq!(follow_day("2023-2-29".into(), String::new()), None);
    assert_eq!(follow_day("2023-2-28".into(), "分类".into()), None);
    let result = |old: &str, next: &str, prev, remote| {
        follow_change(old.into(), next.into(), prev, remote, vec![], vec![])
    };
    assert!(!result("", "2026-2-9", None, None).unwrap().updated);
    assert!(result("2026-2-9", "2026/2/10", None, None).unwrap().updated);
    assert_eq!(
        result("2026-02-10", "2026-2-9", None, None).unwrap().stamp,
        "2026-02-10"
    );
    assert!(
        result("2026-02-10", "2026-2-10", Some(2), Some(3))
            .unwrap()
            .updated
    );
    assert!(result("2026-02-10", "2026-2-11", Some(2), Some(2)).is_none());
    let chapters = |n: Vec<&str>| {
        follow_change(
            "".into(),
            "".into(),
            None,
            None,
            vec!["a".into(), "b".into()],
            n.into_iter().map(String::from).collect(),
        )
        .unwrap()
        .updated
    };
    assert!(!chapters(vec!["b", "a"]));
    assert!(chapters(vec!["c", "a"]));
}
