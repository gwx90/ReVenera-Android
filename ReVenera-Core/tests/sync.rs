//! Exercise the same pure rules in the lean Android build and full shelf.
use revenera_core::{sync_covers, sync_inventory, sync_write_condition};
use serde_json::{json, Value};
use std::collections::HashMap;

const SAMPLE: &str = include_str!("../../protocol/library/v1/reading.json");

#[test]
fn write_conditions_accept_only_create_or_a_single_strong_etag() {
    for (etag, key, value) in [
        ("", "If-None-Match", "*"),
        ("\"\"", "If-Match", "\"\""),
        ("\"version,2\"", "If-Match", "\"version,2\""),
    ] {
        let condition = sync_write_condition(etag.into()).unwrap();
        assert_eq!(
            (condition.header.as_str(), condition.value.as_str()),
            (key, value)
        );
    }
    for invalid in [
        "*",
        "W/\"v1\"",
        "\"bad tag\"",
        "\"a\",\"b\"",
        "\"a\rb\"",
        "\"",
    ] {
        assert!(sync_write_condition(invalid.into()).is_none());
    }
    assert!(sync_write_condition(format!("\"{}\"", "a".repeat(511))).is_none());
}

#[test]
fn replacing_a_remote_copy_preserves_each_mapped_identity_and_all_selected_sections() {
    let mut remote: Value = serde_json::from_str(SAMPLE).unwrap();
    remote["host"]["pictures"] = json!([remote["host"]["local"][0]]);
    remote["pictures"] = json!([{"book":remote["downloads"][0]["book"], "chapter":remote["downloads"][0]["chapter"], "page":1, "image":"YQ=="}]);
    let scope = vec!["one".to_owned(), "two".to_owned()];
    let renamed = HashMap::from([("chapters.cbz".into(), "副本.cbz".into())]);
    let review = sync_inventory(remote.to_string(), renamed, scope.clone()).unwrap();
    let covers = |data: &Value| {
        sync_covers(
            review.clone(),
            data.to_string(),
            vec!["two".into(), "one".into()],
        )
    };
    let mut copy = remote.clone();
    assert!(!covers(&copy));
    copy["host"]["local"][0]["id"] = json!("副本.cbz");
    copy["host"]["pictures"][0]["id"] = json!("副本.cbz");
    copy["favorites"][1]["book"]["id"] = json!("副本.cbz");
    copy["host"]["local"][0]["page"] = json!(3);
    copy["host"]["online"][0]["page"] = json!(1);
    assert!(covers(&copy));
    assert!(!sync_covers(
        review.clone(),
        copy.to_string(),
        vec!["two".into()]
    ));
    for (path, value) in [
        ("/host/local/0/digest", json!("3".repeat(64))),
        ("/host/local/0/mode", json!("")),
        ("/host/online", json!([])),
        ("/host/online/0/chapter", json!("2".repeat(64))),
        ("/host/pictures/0/pageKey", json!("Other.png")),
        ("/host/preferences/theme", json!("")),
        ("/favorites/0/folder", json!("默认收藏")),
        ("/downloads/0/chapter/group", json!("another-volume")),
        ("/pictures/0/image", json!("Yg==")),
        ("/pictures/0/page", json!(2)),
    ] {
        let mut missing = copy.clone();
        *missing.pointer_mut(path).unwrap() = value;
        assert!(!covers(&missing), "{path}");
    }
}

#[test]
fn a_single_position_cannot_replace_two_original_chapters() {
    let mut original: Value = serde_json::from_str(SAMPLE).unwrap();
    let mut another = original["host"]["online"][0].clone();
    another["chapter"] = json!("2".repeat(64));
    original["host"]["online"]
        .as_array_mut()
        .unwrap()
        .push(another);
    let inventory = sync_inventory(original.to_string(), HashMap::new(), vec![]).unwrap();
    assert!(sync_covers(inventory.clone(), original.to_string(), vec![]));
    assert!(!sync_covers(inventory, SAMPLE.into(), vec![]));
    assert!(sync_inventory("{}".into(), HashMap::new(), vec![]).is_none());
    assert!(!sync_covers(vec![], SAMPLE.into(), vec![]));
}
