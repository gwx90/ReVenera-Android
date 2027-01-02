use revenera_core::*;

fn local() -> Vec<HomeBook> {
    ["d", "a", "c", "b"]
        .into_iter()
        .enumerate()
        .map(|(i, id)| HomeBook {
            id: id.into(),
            source: "local".into(),
            favorite: i != 1,
            history: i == 1 || i == 2,
            read: i == 1 || i == 2,
            opens: if i == 0 { 1 } else { 2 },
        })
        .collect()
}
#[test]
fn local_calendar_batches_filters_and_ties() {
    let pick = |scope: &str, unread, rank, limit, batch| {
        home_local(local(), scope.into(), unread, rank, 20000, 1, limit, batch)
    };
    let first = pick("library", false, false, 2, 0);
    assert_eq!(first.total, 4);
    assert_eq!(first.indices, [3, 2]);
    assert_eq!(pick("library", false, false, 1, 0).indices, [3]);
    assert_eq!(pick("library", false, false, 1, 1).indices, [2]);
    assert_eq!(pick("library", false, false, 3, 0).indices, [3, 2, 0]);
    assert_eq!(pick("library", false, false, 3, 1).indices, [1, 3, 2]);
    let next_day = home_local(local(), "library".into(), false, false, 20002, 0, 3, 0);
    assert_eq!(next_day.indices, [2, 0, 1]);
    assert_eq!(pick("library", false, false, 2, 1).indices, [0, 1]);
    assert_eq!(pick("library", false, true, 10, 0).indices, [1, 3, 2, 0]);
    assert_eq!(pick("favorites", false, true, 10, 99).indices, [3, 2, 0]);
    assert_eq!(pick("history", false, true, 1, 0).total, 2);
    assert_eq!(pick("history", true, false, 1, 0).total, 0);
    assert_eq!(pick("other", false, true, 5, 0).total, 0);
    assert_eq!(pick("library", false, true, 0, 0).total, 0);
    let mut items = local();
    items.push(items[0].clone());
    items.push(HomeBook {
        source: "other".into(),
        ..items[0].clone()
    });
    assert_eq!(
        home_local(items, "library".into(), false, false, -1, 0, 10, 0).indices,
        [5, 1, 3, 2, 0]
    );
}
#[test]
fn a_rendered_card_does_not_authorize_itself() {
    let a = ModuleAccess {
        instance: "a".into(),
        revision: "v1".into(),
        capability: "local.ranking".into(),
        scope: "history".into(),
        actions: vec!["read".into(), "open-details".into()],
        enabled: true,
        granted: true,
    };
    let b = ModuleAccess {
        instance: "b".into(),
        ..a.clone()
    };
    let allowed = |old: &ModuleAccess, live: ModuleAccess| {
        home_permits(old.clone(), Some(live), false, "open-details".into(), false)
    };
    assert!(!allowed(
        &a,
        ModuleAccess {
            granted: false,
            ..a.clone()
        }
    ));
    assert!(!allowed(&a, b.clone()));
    assert!(allowed(&b, b.clone()));
    assert!(!allowed(
        &a,
        ModuleAccess {
            scope: "favorites".into(),
            ..a.clone()
        }
    ));
    assert!(!allowed(
        &a,
        ModuleAccess {
            revision: "v2".into(),
            ..a.clone()
        }
    ));
    assert!(!home_permits(a.clone(), None, false, "read".into(), false));
    assert!(!home_permits(
        a.clone(),
        Some(a.clone()),
        true,
        "read".into(),
        false
    ));
    let mut fake = a;
    fake.actions.push("resume".into());
    assert!(!home_permits(
        fake.clone(),
        Some(fake),
        false,
        "resume".into(),
        true
    ));
}

fn row(source: &str, id: &str) -> RuleComic {
    RuleComic {
        key: RuleBookKey {
            source_key: source.into(),
            id: id.into(),
        },
        title: id.into(),
        subtitle: String::new(),
        description: String::new(),
        tags: vec![],
    }
}
#[test]
fn online_keeps_source_rank_and_daily_does_not_resurface_downloads() {
    let books = || {
        vec![
            row("a", "4"),
            row("a", "2"),
            row("b", "2"),
            row("a", "3"),
            row("a", "4"),
            row("a", "5"),
            row("a", "6"),
            row("a", "blocked"),
        ]
    };
    let read = vec![row("a", "2").key];
    let downloads = vec![row("a", "4").key];
    let select = |rank, batch, count| {
        home_online(
            books(),
            vec!["a".into(), "b".into()],
            vec!["Blocked".into()],
            read.clone(),
            downloads.clone(),
            rank,
            20000,
            1,
            count,
            batch,
        )
    };
    assert_eq!(select(true, 0, 10).indices, [0, 1, 2, 3, 5, 6]);
    let all = select(false, 0, 10);
    assert_eq!(all.total, 4);
    let mut ids = all.indices.clone();
    ids.sort();
    assert_eq!(ids, [2, 3, 5, 6]);
    assert_eq!(all, select(false, 0, 10));
    assert_eq!(all.indices[0..2], select(false, 0, 2).indices);
    assert_eq!(all.indices[2..], select(false, 1, 2).indices);
    assert_eq!(
        home_online(
            books(),
            vec![],
            vec![],
            vec![],
            vec![],
            false,
            20000,
            0,
            10,
            0
        )
        .total,
        0
    );
}

#[test]
fn manual_refresh_fills_from_unseen_books_after_filter_changes() {
    let items = (0..24)
        .map(|n| row("x", &n.to_string()))
        .collect::<Vec<_>>();
    let repeated = home_online(
        (0..24).map(|n| row("x", &n.to_string())).collect(),
        vec!["x".into()],
        vec![],
        vec![],
        vec![],
        false,
        42,
        0,
        10,
        0,
    )
    .indices;
    let previous = repeated
        .iter()
        .map(|&i| items[i as usize].key.clone())
        .collect::<Vec<_>>();
    let next = daily_refresh(
        items,
        vec!["x".into()],
        vec![],
        previous[..3].to_vec(),
        vec![],
        false,
        42,
        0,
        10,
        1,
        previous,
    );
    assert_eq!(next.indices.len(), 10);
    assert!(next.indices.iter().all(|i| !repeated.contains(i)));
}
