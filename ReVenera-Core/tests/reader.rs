use revenera_core::{ReaderTargetKind::*, *};

fn episode(group: &str, id: &str) -> ReaderChapter {
    ReaderChapter {
        group: group.into(),
        id: id.into(),
        legacy: String::new(),
    }
}

fn mark(group: &str, id: &str, page: i32) -> ReaderMark {
    ReaderMark {
        key: reader_identity(group.into(), id.into()),
        page,
    }
}

fn entry(id: &str, ep: i32, group: Option<i32>) -> RuleChapter {
    RuleChapter {
        id: Some(id.into()),
        ep,
        group,
    }
}

#[test]
fn utf8_length_and_pair_boundaries_match_portable_v1() {
    assert_eq!(
        mark("卷一", "e/2", 0).key,
        "18f1ecec1d90521f2656ec67aa0b3a265ea5623054d488c48cff70d5530bba7e"
    );
    assert_ne!(mark("a", "bc", 0).key, mark("ab", "c", 0).key);
    assert_ne!(mark("a", "42", 0).key, mark("b", "42", 0).key);
}

#[test]
fn missing_is_distinct_from_unread_or_manual_and_never_uses_an_older_chapter() {
    let catalog = || vec![episode("下", "1"), episode("上", "1")];
    let history = || vec![mark("上", "1", 9), mark("下", "1", 2)];
    assert_eq!(
        reader_target(catalog(), history(), true, None),
        ReaderTarget {
            kind: Resumed,
            index: 1,
            page: 9
        }
    );
    assert_eq!(
        reader_target(catalog(), history(), true, Some(0)),
        ReaderTarget {
            kind: Manual,
            index: 0,
            page: 2
        }
    );
    assert_eq!(reader_target(catalog(), vec![], true, None).kind, Unread);
    for selection in [Some(-1), Some(2)] {
        assert_eq!(
            reader_target(catalog(), history(), true, selection).kind,
            Missing
        );
    }
    let partial = vec![episode("下", "1")];
    assert_eq!(
        reader_target(partial, history(), false, None),
        ReaderTarget {
            kind: Missing,
            index: -1,
            page: 0
        }
    );
    assert_eq!(reader_target(vec![], vec![], true, None).kind, Missing);
}

#[test]
fn ungrouped_requires_a_complete_unique_catalog_and_exact_page_wins() {
    let catalog = || vec![episode("下", "2"), episode("上", "1")];
    let latest = mark("", "2", 4);
    let target = |chapters, complete| reader_target(chapters, vec![latest.clone()], complete, None);
    assert_eq!(target(catalog(), true).page, 4);
    assert_eq!(target(catalog(), false).kind, Missing);
    assert_eq!(
        target(vec![episode("上", "2"), episode("下", "2")], true).kind,
        Missing
    );
    assert_eq!(
        reader_target(
            catalog(),
            vec![latest, mark("上", "1", 11), mark("下", "2", 8)],
            true,
            None
        )
        .page,
        8
    );
    let mut old = catalog();
    old[1].legacy = "old-platform-key".into();
    let history = vec![ReaderMark {
        key: old[1].legacy.clone(),
        page: 3,
    }];
    assert_eq!(reader_target(old, history, false, None).index, 1);
}

#[test]
fn shelf_fallback_starts_fresh_and_preserves_only_the_matching_rows_page() {
    let shelf = |id: &str, mask| {
        reader_shelf(
            vec![entry("a", 1, None), entry("b", 2, None)],
            mask,
            Some(entry(id, 1, None)),
            7,
        )
    };
    assert_eq!(
        shelf("b", vec![false, true]).unwrap(),
        ReaderTarget {
            kind: Resumed,
            index: 1,
            page: 6
        }
    );
    assert_eq!(shelf("a", vec![false, true]).unwrap().page, 0);
    assert_eq!(shelf("gone", vec![true, true]).unwrap().page, 0);
    assert!(shelf("b", vec![false, false]).is_none());
    assert!(shelf("b", vec![true]).is_none());
}

#[test]
fn read_marks_follow_reordered_ids_and_qualify_repetitions() {
    let ch = |g| entry("a,b", 1, Some(g));
    let marks = reader_mark_read(vec!["2-1".into(), "2-2".into()], ch(2), true, true, None);
    assert_eq!(marks, ["2-2", "eid:2:YSxi"]);
    let promoted = reader_mark_read(marks, ch(2), true, true, Some("下卷".into()));
    let stable = reader_mark_id(Some("a,b".into()), Some(1), Some("下卷".into())).unwrap();
    assert_eq!(promoted, ["2-2", &stable]);
    assert_eq!(
        reader_mark_read(promoted.clone(), ch(1), true, false, Some("下卷".into())),
        promoted
    );
    assert_ne!(
        Some(stable),
        reader_mark_id(Some("a,b".into()), Some(2), Some("上卷".into()))
    );
    assert!(!reader_is_read(ch(2), ch(1), true, false, false, true));
    assert!(reader_is_read(
        ch(2),
        entry("a,b", 4, Some(2)),
        true,
        false,
        false,
        true
    ));
    assert!(!reader_is_read(
        ch(2),
        entry("different", 1, Some(2)),
        false,
        false,
        true,
        true
    ));
    assert!(reader_is_read(
        ch(2),
        entry("different", 2, Some(2)),
        false,
        false,
        true,
        true
    ));
    assert!(reader_mark_read(vec![], ch(1), false, true, None).is_empty());
}

#[test]
fn bookmarks_require_a_unique_key_and_keep_pages_scoped_to_the_book() {
    let key = |book: &str, path: &str, page| reader_bookmark_key(book.into(), path.into(), page);
    assert_eq!(key("a", "1", 1), key("a", "1", 3));
    assert_ne!(key("a", "", 1), key("a", "1", 1));
    assert_ne!(key("a", "", 1), key("b", "", 1));
    assert_eq!(
        reader_bookmark(vec!["b".into(), "a".into()], "a".into()),
        Some(1)
    );
    assert_eq!(
        reader_bookmark(vec!["a".into(), "a".into()], "a".into()),
        None
    );
}

#[test]
fn manual_navigation_respects_groups_and_automatic_navigation_stops() {
    assert_eq!(reader_step(0, 3, -1, false, true, true), Some(-1));
    assert_eq!(reader_step(2, 3, 1, false, true, true), Some(3));
    assert_eq!(reader_step(2, 3, 1, true, true, true), None);
    assert_eq!(reader_step(2, 3, 1, false, true, false), None);
    assert_eq!(reader_step(0, 0, 1, false, true, true), None);
    let groups = || vec![Some(1), Some(1), Some(2)];
    assert_eq!(reader_adjacent(groups(), 0, 1), Some(1));
    assert_eq!(reader_adjacent(groups(), 1, 1), None);
    assert_eq!(reader_page_number(1, true, false), 0);
    assert_eq!(reader_page_number(i32::MAX, false, true), i32::MAX);
    assert_eq!(reader_page(-1, 4), 0);
    assert_eq!(reader_page(4, 4), 3);
}

#[test]
fn spreads_preserve_an_odd_tail_and_never_pair_across_chapters() {
    let spread = |p| reader_spread(p, 8, vec![3, 7], 2, false);
    assert_eq!(
        spread(2),
        ReaderSpread {
            first: 2,
            count: 1,
            previous: 0,
            next: 3,
            auto_next: -1
        }
    );
    assert_eq!(spread(3).previous, 2);
    assert_eq!(spread(7).previous, 5);
    assert_eq!(spread(1).first, 1);
    assert_eq!(spread(8).count, 0);
    for columns in 1..=5 {
        for single in [false, true] {
            for split in 1..20 {
                let mut page = 0;
                let mut previous = -1;
                loop {
                    let row = reader_spread(page, 30, vec![split], columns, single);
                    assert_eq!(row.previous, previous);
                    assert!(row.count > 0 && row.count <= columns);
                    assert!(page >= split || page + row.count <= split);
                    assert_eq!(row.auto_next < 0, [split, 30].contains(&(page + row.count)));
                    if row.next < 0 {
                        assert_eq!(page + row.count, 30);
                        break;
                    }
                    previous = page;
                    page = row.next;
                }
            }
            for total in [1, 2, 13, 24, 45] {
                let last = reader_screen(total - 1, columns, single);
                let mut pages = Vec::new();
                for screen in 0..=last {
                    let start = reader_screen_start(screen, columns, single);
                    let row = reader_spread(start, total, vec![], columns, single);
                    if single && screen == 0 {
                        assert_eq!(row.count, 1);
                    }
                    for image in start..start + row.count {
                        assert_eq!(reader_screen(image, columns, single), screen);
                        pages.push(image);
                    }
                }
                assert_eq!(pages, (0..total).collect::<Vec<_>>());
            }
        }
    }
}

#[test]
fn preference_fields_inherit_independently() {
    let set = |v: &str| Some(v.to_owned());
    assert_eq!(
        reader_preferences(
            vec![set("on"), set("1"), set("LTR")],
            vec![set("off"), set("2")],
            vec![None, set("0"), None, set("")]
        ),
        vec![set("off"), set("0"), set("LTR"), set("")]
    );
}

#[test]
fn current_matches_the_details_directory_and_preserves_legacy_ordinals() {
    assert_eq!(
        reader_repeated_ids(vec!["a".into(), "b".into(), "b".into(), "b".into()]),
        ["b"]
    );
    let old = || entry("same", 1, Some(2));
    assert!(reader_current(old(), entry("same", 3, Some(1)), false));
    assert!(!reader_current(old(), entry("same", 3, Some(1)), true));
    assert!(!reader_current(old(), entry("new", 1, Some(2)), false));
    assert!(reader_current(entry("", 1, Some(2)), old(), true));
    assert!(!reader_current(entry("", 1, Some(1)), old(), true));
}
