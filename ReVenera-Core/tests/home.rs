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
    assert_eq!(pick("library", false, false, 2, 0).indices, [3, 2]);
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
