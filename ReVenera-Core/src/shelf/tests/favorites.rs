use super::*;

#[test]
fn reading_visit_does_not_undo_manual_order_when_switching_chapters() {
    let (_dir, s) = setup(|_, _| panic!("local operation"));
    for id in ["a", "b"] {
        s.execute(&json!({"op":"favorite","folder":"默认收藏","book":{"key":"@local","id":id,"title":id}})).unwrap();
    }
    s.execute(&json!({"op":"order","order":"first"})).unwrap();
    let visit = |v: &str| {
        s.execute(&json!({"op":"read","key":"@local","id":"b","visit":v}))
            .unwrap()
    };
    assert_eq!(visit("window1")["favorites"][0]["book"]["id"], "b");
    let manual = s
        .execute(&json!({"op":"reorder","folder":"默认收藏","key":"@local","id":"b","index":1}))
        .unwrap();
    assert_eq!(manual["favorites"][1]["book"]["id"], "b");
    assert_eq!(visit("window1"), manual);
    assert_eq!(visit("window2")["favorites"][0]["book"]["id"], "b");
}

#[test]
fn stale_follow_result_cannot_update_a_reopened_subscription() {
    let (ready, started) = mpsc::channel();
    let (release, wait) = mpsc::channel();
    let wait = Mutex::new(wait);
    let (_dir, s) = setup(move |_, _| {
        ready.send(()).unwrap();
        wait.lock()
            .unwrap()
            .recv_timeout(Duration::from_secs(5))
            .unwrap();
        reply("{}")
    });
    let script = r#"class Delayed extends ComicSource {
        key="delayed";name="Test";version="1.0.0";
        comic={loadInfo:async()=>{await Network.sendRequest("GET","https://delayed.invalid/check",{},null);
          return {title:"book",updateTime:"2026-02-02"}},loadEp:()=>({images:[]})}
    }"#;
    let preview = s.execute(&json!({"op":"prepare","script":script})).unwrap();
    s.execute(
        &json!({"op":"commit","ticket":preview["ticket"],"origins":["https://delayed.invalid"]}),
    )
    .unwrap();
    s.execute(&json!({"op":"favorite","folder":"默认收藏","book":{"key":"delayed","id":"id","title":"book"},
             "chapters":[],"updateTime":"2026-02-01"})).unwrap();
    let worker = s.clone();
    let check = thread::spawn(move || worker.execute(&json!({"op":"checkUpdates"})));
    started.recv_timeout(Duration::from_secs(5)).unwrap();
    for enabled in [false, true] {
        s.execute(&json!({"op":"follow","key":"delayed","id":"id","enabled":enabled}))
            .unwrap();
    }
    release.send(()).unwrap();
    let old = check.join().unwrap().unwrap();
    assert_eq!(old["failures"], 0);
    assert_eq!(old["favorites"][0]["updated"], false);
    release.send(()).unwrap();
    let next = s.execute(&json!({"op":"checkUpdates"})).unwrap();
    assert_eq!(next["favorites"][0]["updated"], true);
}

#[test]
fn picture_ticket_cannot_be_reused_for_another_page_or_group() {
    let (_dir, s) = setup(|_, _| png_response());
    chapter_job(&s);
    let request =
        json!({"op":"pages","key":"pages","id":"../series","chapter":"../chapter","group":"卷一"});
    let pages = s.execute(&request).unwrap();
    let save = |page, group: &str| {
        s.execute(
            &json!({"op":"picture","book":{"key":"pages","id":"../series","title":"book"},
             "chapter":{"id":"../chapter","group":group},"page":page,"url":pages["images"][1]}),
        )
    };
    assert_eq!(save(0, "卷一"), Err("stale"));
    assert_eq!(save(1, "卷二"), Err("stale"));
    assert_eq!(save(1, "卷一").unwrap()["pictures"][0]["page"], 1);
    assert_eq!(
        save(1, "卷一").unwrap()["pictures"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn removing_folder_keeps_existing_destination_and_distinct_source_ids() {
    let (_dir, s) = setup(|_, _| panic!("local operation"));
    s.execute(&json!({"op":"folder","folder":"temporary"}))
        .unwrap();
    s.execute(&json!({"op":"insert","value":"first"})).unwrap();
    for (folder, key, title) in [
        ("默认收藏", "x", "original"),
        ("temporary", "x", "duplicate"),
        ("temporary", "y", "other"),
    ] {
        s.execute(&json!({"op":"favorite","copy":true,"folder":folder,
            "book":{"key":key,"id":"001","title":title}}))
            .unwrap();
    }
    let current = s
        .execute(&json!({"op":"removeFolder","folder":"temporary"}))
        .unwrap();
    assert_eq!(current["favorites"].as_array().unwrap().len(), 2);
    assert_eq!(current["favorites"][0]["book"]["title"], "original");
    assert_eq!(current["favorites"][1]["book"]["key"], "y");
}
