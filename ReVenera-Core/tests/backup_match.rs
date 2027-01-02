use revenera_core::{backup_copy_plan, backup_pages, BackupCopy, BackupPageRef};

fn book(id: &str, digest: &str) -> BackupCopy {
    BackupCopy {
        id: id.to_owned(),
        digest: digest.to_owned(),
    }
}

fn resolve(entries: Vec<BackupCopy>, copies: Vec<BackupCopy>) -> Vec<i32> {
    let result = backup_copy_plan(entries, copies);
    assert!(result.fingerprint.is_empty());
    result.targets
}

#[test]
fn verifies_only_named_candidates_until_a_digest_needs_a_search() {
    let entries = vec![book("A", "one"), book("B", "")];
    let mut copies = vec![book("B", ""), book("A", ""), book("C", "")];
    let plan = backup_copy_plan(entries.clone(), copies.clone());
    assert_eq!(plan.fingerprint, [0, 1]);
    assert!(plan.targets.is_empty());
    copies[0].digest = "two".into();
    copies[1].digest = "one".into();
    assert_eq!(resolve(entries.clone(), copies.clone()), [1, 0]);
    copies[1].digest = "other".into();
    let plan = backup_copy_plan(entries, copies);
    assert_eq!(plan.fingerprint, [2]);
}

#[test]
fn maps_only_unique_renames_and_prefers_exact_identity() {
    let entries = || vec![book("旧名.cbz", "same")];
    let first = book("first.cbz", "same");
    let second = book("second.cbz", "same");
    let namesake = book("旧名.cbz", "wrong");
    assert_eq!(resolve(entries(), vec![namesake.clone()]), [-1]);
    assert_eq!(resolve(entries(), vec![namesake, first.clone()]), [1]);
    assert_eq!(
        resolve(entries(), vec![first.clone(), second.clone()]),
        [-1]
    );
    assert_eq!(
        resolve(entries(), vec![first, entries().remove(0), second]),
        [1]
    );
    assert_eq!(
        resolve(vec![book("old", "")], vec![book("new", "one")]),
        [-1]
    );
    assert_eq!(
        resolve(
            vec![book("old", "")],
            vec![book("old", "one"), book("old", "two")]
        ),
        [-1]
    );
}

#[test]
fn no_name_or_picture_can_override_a_stronger_identity() {
    let entries = vec![book("A", ""), book("A", "old"), book("A", "")];
    let copies = vec![book("A", "other"), book("new", "old")];
    assert_eq!(resolve(entries.clone(), copies.clone()), [1, 1, 1]);
    let mut conflict = entries;
    conflict.push(book("A", "other"));
    assert_eq!(resolve(conflict, copies), [-1; 4]);
    assert_eq!(
        resolve(
            vec![book("old", "one"), book("other", "one")],
            vec![book("new", "one")]
        ),
        [-1, -1]
    );
    assert_eq!(
        resolve(
            vec![book("old", "one"), book("new", "one")],
            vec![book("new", "one")]
        ),
        [-1, 0]
    );
}

#[test]
fn actual_page_key_beats_ordinal_and_missing_pages_do_not_fall_back() {
    let keys = ["a", "b", "b", "卷二/第10话/10.png"]
        .map(str::to_owned)
        .to_vec();
    let row = |key: &str, page| BackupPageRef {
        key: key.into(),
        page,
    };
    let refs = vec![
        row("卷二/第10话/10.png", 1),
        row("b", 2),
        row("missing", 3),
        row("", 1),
        row("", 5),
    ];
    assert_eq!(backup_pages(keys, 4, refs), [3, -1, -1, 0, -1]);
    assert_eq!(
        backup_pages(vec![], 3, vec![row("", 3), row("path", 1), row("", 0)]),
        [2, -1, -1]
    );
}
