use revenera_core::{
    reader_chapter_marks, reader_history, reader_identity, reader_merge_read, reader_positions,
    reader_target, reader_title, ReaderChapter, ReaderEntry, ReaderMark, ReaderTargetKind,
};

fn digest(a: &str, b: &str) -> String {
    reader_identity(a.into(), b.into())
}

#[test]
fn a_chapter_is_independent_but_the_history_card_is_per_source_and_work() {
    let entry = |source: &str, volume: &str, order| ReaderEntry {
        book: digest(source, "007"),
        chapter: digest(volume, "1"),
        order,
    };
    let rows = vec![
        entry("a", "下", 15),
        entry("a", "上", 12),
        entry("b", "上", 13),
        entry("a", "下", 9),
        entry("@local", "", 11),
    ];
    let merged = reader_history(rows.clone(), 1, false, vec![]);
    assert_eq!(merged.positions, [0, 2, 1, 4]);
    assert_eq!(merged.recent, [0, 2, 4]);
    let private = reader_history(rows.clone(), 1, true, vec![]);
    assert_eq!(private.positions, [2, 1, 4, 3]);
    assert_eq!(private.recent, [2, 1, 4]);
    let removed = reader_history(rows, 1, false, vec![digest("a", "007")]);
    assert_eq!(removed.positions, [2, 4]);
    assert_eq!(removed.recent, [2, 4]);
    assert_eq!(
        reader_merge_read(
            vec!["1".into(), "2-1".into()],
            vec!["2-1".into(), "eid::MQ".into()]
        ),
        ["1", "2-1", "eid::MQ"]
    );
}

#[test]
fn stable_import_order_does_not_truncate_local_history_at_the_portable_limit() {
    let mut rows: Vec<_> = (0..2050)
        .map(|i| ReaderEntry {
            book: "a".into(),
            chapter: i.to_string(),
            order: 0,
        })
        .collect();
    rows.insert(0, rows[2049].clone());
    let view = reader_history(rows, 1, false, vec![]);
    assert_eq!(view.recent, [0]);
    assert_eq!(view.positions, (0..2050).collect::<Vec<_>>());
}

#[test]
fn directory_and_resume_agree_across_reordering_legacy_ids_and_missing_volumes() {
    let chapter = |group: &str, id: &str| ReaderChapter {
        group: group.into(),
        id: id.into(),
        legacy: String::new(),
    };
    let mut chapters = vec![chapter("上", "1"), chapter("下", "1"), chapter("下", "2")];
    chapters[0].legacy = "old".into();
    let keys = vec![
        digest("", "2"),
        digest("下", "1"),
        digest("上", "1"),
        digest("", "1"),
        digest("下", "2"),
        "old".into(),
        "missing".into(),
    ];
    let marks: Vec<_> = keys
        .iter()
        .enumerate()
        .map(|(i, key)| ReaderMark {
            key: key.clone(),
            page: i as i32 + 1,
        })
        .collect();
    assert_eq!(
        reader_positions(chapters.clone(), keys.clone(), true),
        [2, 1, 0, -1, 2, 0, -1]
    );
    assert_eq!(
        reader_chapter_marks(chapters.clone(), keys.clone(), true),
        [2, 1, 4]
    );
    assert_eq!(
        reader_target(chapters.clone(), marks.clone(), true, None).page,
        5
    );
    chapters.reverse();
    assert_eq!(
        reader_chapter_marks(chapters.clone(), keys.clone(), true),
        [4, 1, 2]
    );
    assert_eq!(
        reader_target(chapters.clone(), marks.clone(), true, Some(2)).page,
        3
    );
    assert_eq!(
        reader_target(chapters.clone(), marks, false, None).kind,
        ReaderTargetKind::Missing
    );
    assert_eq!(
        reader_positions(chapters.clone(), keys.clone(), false),
        [-1, 1, 2, -1, 0, 2, -1]
    );
    chapters.push(chapters[0].clone());
    assert_eq!(reader_chapter_marks(chapters, keys, true), [-1, 1, 2, -1]);
}

#[test]
fn a_local_route_must_not_save_a_url_or_credentials_from_the_catalog() {
    let title = |id: &str, label: &str| reader_title("f5_a".into(), id.into(), label.into());
    assert_eq!(title("作品/007", "风眼").as_deref(), Some("风眼"));
    assert_eq!(
        title("007", "https://example.test/?token=hi").as_deref(),
        Some("")
    );
    for id in [
        "",
        "https://example.test/x",
        "//a/b",
        "007?token=hi",
        "Bearer secret",
        "a\nb",
    ] {
        assert_eq!(title(id, "title"), None);
    }
    assert_eq!(reader_title("local".into(), "a".into(), "".into()), None);
}

#[test]
fn a_page_turn_or_confirmed_import_wins_even_if_the_device_clock_went_backwards() {
    let at = |chapter: &str, order| ReaderEntry {
        book: "book".into(),
        chapter: chapter.into(),
        order,
    };
    let rows = vec![at("A", 1), at("B", 30), at("A", 20)];
    // The old A is from a device with a fast clock. Dropping index 0 here
    // would silently discard the new page despite a successful save.
    let applied = reader_history(rows.clone(), 1, false, vec![]);
    assert_eq!(applied.positions, [0, 1]);
    assert_eq!(applied.recent, [0]);
    assert_eq!(reader_history(rows, 1, true, vec![]).positions, [1, 2]);
}
