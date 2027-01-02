use revenera_core::{backup_plan, BackupError};
use serde_json::{json, Value};

const SAMPLE: &str = include_str!("../../protocol/library/v1/reading.json");
fn sample() -> Value {
    serde_json::from_str(SAMPLE).unwrap()
}

#[test]
fn portable_replay_matches_an_empty_shelf_without_losing_positions() {
    let first = backup_plan(SAMPLE.into(), vec![], true).unwrap();
    let restored = backup_plan(first.content.clone(), vec![], false).unwrap();
    assert_eq!(first.content, restored.content);
    assert_eq!(first.skipped, 0);
    assert_eq!(
        (first.local, first.online, first.favorites, first.downloads),
        (1, 1, 2, 1)
    );
    let value: Value = serde_json::from_str(&first.content).unwrap();
    assert_eq!(value["host"], sample()["host"]);
    assert_eq!(value["downloads"][0]["chapter"]["group"], "下卷");
}

#[test]
fn same_names_preserve_fingerprints_when_positions_are_not_selected() {
    let plan = backup_plan(
        SAMPLE.into(),
        vec!["history".into(), "preferences".into()],
        true,
    )
    .unwrap();
    let data: Value = serde_json::from_str(&plan.content).unwrap();
    assert_eq!(data["host"], json!({}));
    assert!(data.get("insert").is_none() && data.get("order").is_none());
    assert_eq!(
        plan.file_hints["chapters.cbz"],
        sample()["host"]["local"][0]["digest"]
    );
    assert_eq!(plan.rollback, ["favorites", "downloads"]);
    assert!(plan.skipped > 0);
    assert!(!plan.content.contains("10.png") && !plan.content.contains("82222b91"));
    assert!(backup_plan(SAMPLE.into(), vec!["typo".into()], true).is_err());
}

#[test]
fn first_point_wins_per_chapter_on_every_host() {
    let mut v = sample();
    let mut older = v["host"]["online"][0].clone();
    older["page"] = json!(1);
    v["host"]["online"]
        .as_array_mut()
        .unwrap()
        .push(older.clone());
    older["chapter"] = json!("1".repeat(64));
    v["host"]["online"].as_array_mut().unwrap().push(older);
    let download = v["downloads"][0].clone();
    v["downloads"].as_array_mut().unwrap().push(download);
    let multi = backup_plan(v.to_string(), vec![], false).unwrap();
    assert_eq!((multi.online, multi.downloads, multi.skipped), (2, 1, 2));
    let android = backup_plan(v.to_string(), vec![], true).unwrap();
    assert_eq!(
        (android.online, android.downloads, android.skipped),
        (2, 1, 2)
    );
    assert_eq!(android.content, multi.content);
    let data: Value = serde_json::from_str(&android.content).unwrap();
    assert_eq!(data["host"]["online"][0]["page"], 2);
}

#[test]
fn validation_is_shared_before_any_storage_or_authorization() {
    for broken in [
        json!({"id":"a.cbz","title":"only"}),
        json!({"id":"..","page":1}),
        json!({"id":"a.cbz","page":1,"total":0,"token":"secret"}),
        json!({"id":"a.cbz","page":2,"total":1}),
        json!({"id":"a","page":1,"mode":true}),
        json!({"id":"a","page":1,"unknown":null}),
        json!({"id":"a","page":null}),
    ] {
        let mut v = sample();
        v["host"]["local"][0] = broken;
        assert!(matches!(
            backup_plan(v.to_string(), vec![], true),
            Err(BackupError::Invalid)
        ));
    }
    let mut v = sample();
    v["favorites"][0]["book"]["password"] = json!("secret");
    assert!(backup_plan(v.to_string(), vec![], true).is_err());
    assert!(matches!(
        backup_plan(" ".repeat((16 << 20) + 1), vec![], true),
        Err(BackupError::Limit)
    ));
    assert!(matches!(
        backup_plan(
            SAMPLE.replace("\"version\": 1", "\"version\": 2"),
            vec![],
            true
        ),
        Err(BackupError::Unsupported)
    ));
}

#[test]
fn nullable_v1_fields_are_absent_on_all_adapters() {
    let mut v = sample();
    v["host"]["preferences"] = json!({"theme": "", "start":null});
    v["host"]["local"][0]["mode"] = Value::Null;
    v["host"]["online"][0]["android"] = Value::Null;
    v["host"]["pictures"] = Value::Null;
    for android in [false, true] {
        let plan = backup_plan(v.to_string(), vec![], android).unwrap();
        let data: Value = serde_json::from_str(&plan.content).unwrap();
        assert_eq!(data["host"]["preferences"], json!({"theme":""}));
        assert!(data["host"]["local"][0].get("mode").is_none());
        assert!(data["host"]["online"][0].get("android").is_none());
        assert!(data["host"].get("pictures").is_none());
        assert_eq!(plan.skipped, 0);
    }
}

#[test]
fn two_volumes_with_the_same_id_survive_both_portable_adapters() {
    let sample = include_str!("../../protocol/library/v1/multi-chapter.json");
    let mut content = sample.to_string();
    let expected: Value = serde_json::from_str(sample).unwrap();
    let review =
        revenera_core::sync_inventory(content.clone(), Default::default(), vec![]).unwrap();
    for android in [true, false, true] {
        let plan = backup_plan(content, vec![], android).unwrap();
        assert_eq!((plan.online, plan.skipped), (2, 0));
        content = plan.content;
        let rows: Value = serde_json::from_str(&content).unwrap();
        assert_eq!(rows["host"], expected["host"]);
        assert!(revenera_core::sync_covers(
            review.clone(),
            content.clone(),
            vec![]
        ));
    }
}

#[test]
fn android_volume_names_are_optional_and_bound_to_the_chapter_digest() {
    let mut v: Value =
        serde_json::from_str(include_str!("../../protocol/library/v1/multi-chapter.json")).unwrap();
    for (i, name) in ["下卷", "上卷"].iter().enumerate() {
        v["host"]["online"][i]["android"] = json!({
            "key":"f5_a", "id":"007", "title":"风眼", "eid":"e/2", "ep":1, "read":"1-1,2-1",
            "group":2-i, "groupName":name
        });
    }
    for android in [false, true] {
        let plan = backup_plan(v.to_string(), vec![], android).unwrap();
        assert_eq!((plan.online, plan.skipped), (2, 0));
        assert_eq!(
            serde_json::from_str::<Value>(&plan.content).unwrap()["host"],
            v["host"]
        );
        for (field, bad) in [
            ("groupName", json!("上卷")),
            ("groupName", json!(3)),
            ("groupName", Value::Null),
            ("group", Value::Null),
            ("groupName", json!("x".repeat(8193))),
        ] {
            let mut broken = v.clone();
            broken["host"]["online"][0]["android"][field] = bad;
            assert!(matches!(
                backup_plan(broken.to_string(), vec![], android),
                Err(BackupError::Invalid)
            ));
        }
    }
    let old = &mut v["host"]["online"][1];
    old["android"]["groupName"] = Value::Null;
    old["chapter"] = json!(revenera_core::reader_identity("".into(), "e/2".into()));
    assert_eq!(backup_plan(v.to_string(), vec![], true).unwrap().online, 2);
}

#[test]
fn android_reports_unsupported_images_separately_from_exclusions_and_duplicates() {
    let mut v = sample();
    let picture = json!({"book":v["downloads"][0]["book"],"chapter":v["downloads"][0]["chapter"],
        "page":1,"image":"YQ=="});
    v["pictures"] = json!([picture, picture]);
    let plan = backup_plan(v.to_string(), vec![], true).unwrap();
    assert_eq!((plan.skipped, plan.unsupported_pictures), (2, 1));
    let excluded = backup_plan(v.to_string(), vec!["pictures".into()], true).unwrap();
    assert_eq!((excluded.skipped, excluded.unsupported_pictures), (2, 0));
    let desktop = backup_plan(v.to_string(), vec![], false).unwrap();
    assert_eq!((desktop.skipped, desktop.unsupported_pictures), (1, 0));
}
