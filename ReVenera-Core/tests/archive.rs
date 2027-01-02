use revenera_core::{archive_layout, reader_bookmark, ArchiveChapter};

fn chapter(title: &str, start: i32, end: i32) -> ArchiveChapter {
    ArchiveChapter {
        title: title.into(),
        start,
        end,
    }
}

fn paths(input: &[&str]) -> Vec<String> {
    input.iter().map(|s| s.to_string()).collect()
}

#[test]
fn orders_folders_first_and_preserves_exact_page_keys() {
    let input = paths(&[
        "v/1/10.png",
        "v/01/10.png",
        "v/cover.PNG",
        "v/1/2.png",
        "v/01/2.png",
        "v/01/02.png",
        "v/01/cover.png",
        "v/1/._2.png",
        "__MACOSX/x.png",
    ]);
    let plan = archive_layout(input.clone(), vec![]).unwrap();
    assert_eq!(plan.cover, 2);
    assert_eq!(plan.pages, [5, 4, 1, 6, 3, 0]);
    assert_eq!(plan.chapters, [chapter("v/01", 1, 4), chapter("v/1", 5, 6)]);
    let ordered = plan
        .pages
        .iter()
        .map(|&i| input[i as usize].clone())
        .collect::<Vec<_>>();
    assert_eq!(
        reader_bookmark(ordered.clone(), "v/1/2.png".into()),
        Some(4)
    );
    assert_eq!(reader_bookmark(ordered.clone(), "2.png".into()), None);
    assert_eq!(reader_bookmark(ordered, "v/1/02.png".into()), None);
}

#[test]
fn recovers_old_ordinals_without_accepting_gaps_or_overflow() {
    let images = paths(&["4.png", "3.png", "1.png", "2.png"]);
    let first = chapter("甲", 1, 2);
    for second in [chapter("乙", 2, 3), chapter("乙", 3, 4)] {
        let plan = archive_layout(images.clone(), vec![first.clone(), second]).unwrap();
        assert_eq!(plan.pages, [2, 3, 1, 0]);
        assert_eq!(plan.cover, 2);
        assert_eq!(plan.chapters, [first.clone(), chapter("乙", 3, 4)]);
    }
    for bounds in [(2, 4), (4, 4), (3, 3), (0, 4), (-1, i32::MAX)] {
        assert!(archive_layout(
            images.clone(),
            vec![first.clone(), chapter("乙", bounds.0, bounds.1)]
        )
        .is_none());
    }
    assert!(archive_layout(images, vec![]).unwrap().chapters.is_empty());
}

#[test]
fn no_aliases_or_unsafe_members() {
    for invalid in [
        "a.PNG",
        "/absolute.png",
        "dir//1.png",
        "../1.png",
        "C:/1.png",
        "x/../2.png",
        "a\\x.png",
        "x/./2.png",
        "x/ /2.png",
        "x/\0.png",
    ] {
        assert_eq!(
            archive_layout(paths(&["A.png", invalid]), vec![]),
            None,
            "{invalid:?}"
        );
    }
    assert_eq!(
        archive_layout(paths(&["cover.jpg", "cover.png", "1.png"]), vec![]),
        None
    );
    assert_eq!(archive_layout(paths(&["cover.jpg"]), vec![]), None);
    assert_eq!(
        archive_layout(paths(&["__MACOSX/._cover.png"]), vec![]),
        None
    );
    assert_eq!(reader_bookmark(paths(&["a", "a"]), "a".into()), None);
}

#[test]
fn long_numbers_do_not_overflow_or_depend_on_numeric_padding() {
    let pages = paths(&[
        "1/100000000000000000000.png",
        "1/99999999999999999999.png",
        "1/02b.png",
        "1/2a.png",
    ]);
    assert_eq!(archive_layout(pages, vec![]).unwrap().pages, [3, 2, 1, 0]);
}
