use super::*;

const BOOK: &[u8] = include_bytes!("../../../../protocol/reading/chapters.cbz");

fn archive(s: &SourceShelf, url: &str) -> Value {
    let code = r#"class Package extends ComicSource {
        name="Archive"; key="whole"; version="1.0.0";
        comic = {archive: {
            getArchives: id => [{id:"007", title:"Original", description:"Four pages"}],
            getDownloadUrl: (id, aid) => id==="a" && aid==="007" ? "__url__" : null
        }};
    }"#
    .replace("__url__", url);
    let preview = s.execute(&json!({"op":"prepare","script":code})).unwrap();
    s.execute(
        &json!({"op":"commit","ticket":preview["ticket"],"origins":["https://books.invalid"]}),
    )
    .unwrap();
    let choices = s
        .execute(&json!({"op":"archives","key":"whole","id":"a"}))
        .unwrap();
    assert_eq!(choices["items"][0]["id"], "007");
    assert!(!choices.to_string().contains("private"));
    json!({"op":"enqueue","book":{"key":"whole","id":"a","title":"Book"},
        "archive":"007","scriptDigest":choices["scriptDigest"]})
}

#[test]
fn whole_book_is_published_in_directory_order_or_not_at_all() {
    let (dir, s) = setup(|req, _| {
        assert_eq!(req.uri().host(), Some("books.invalid"));
        Ok(Response::builder()
            .header("Content-Length", BOOK.len())
            .body(BOOK.to_vec())
            .unwrap())
    });
    let request = archive(&s, "https://books.invalid/comic?signature=private");
    let queued = s.execute(&request).unwrap();
    let id = &queued["downloads"][0]["job"];
    assert!(id.is_string());
    let detail = json!({"op":"offlineDetail","key":"whole","id":"a"});
    assert!(s.execute(&detail).is_err());
    assert!(s.execute(&request).is_err());
    let step = json!({"op":"step","job":id});
    s.execute(&json!({"op":"pause","job":id})).unwrap();
    assert_eq!(
        s.execute(&step).unwrap()["downloads"][0]["status"],
        "paused"
    );
    s.execute(&json!({"op":"resume","job":id})).unwrap();
    let result = s.execute(&step).unwrap();
    let jobs = result["downloads"].as_array().unwrap();
    assert_eq!(jobs.len(), 2, "{result}");
    assert!(jobs
        .iter()
        .all(|j| j["status"] == "complete" && j["done"] == 2));
    assert!(
        !std::fs::read_to_string(dir.path().join("personal/library.json"))
            .unwrap()
            .contains("private")
    );
    s.execute(&json!({"op":"remove","key":"whole"})).unwrap();
    drop(s);
    let s = SourceShelf::new(dir.path().display().to_string(), false, vec![42; 32]).unwrap();
    let chapters = s.execute(&detail).unwrap()["chapters"].clone();
    assert_eq!(chapters.as_array().unwrap().len(), 2);
    assert_eq!(chapters[1]["id"], jobs[1]["chapter"]["id"]);
    let pages=s.execute(&json!({"op":"offlinePages","key":"whole","id":"a","chapter":chapters[1]["id"],"group":chapters[1]["group"]})).unwrap();
    let page = s
        .execute(&json!({"op":"image","key":"whole","url":pages["images"][1]}))
        .unwrap();
    assert!(page["bytes"].as_str().unwrap().starts_with("iVBOR"));
}

#[test]
fn unapproved_or_truncated_archives_never_replace_an_offline_book() {
    for url in ["https://other.invalid/file", "https://books.invalid/file"] {
        let (_d, s) = setup(|req, _| {
            assert_eq!(req.uri().host(), Some("books.invalid"));
            Ok(Response::new(BOOK[..100].to_vec()))
        });
        let request = archive(&s, url);
        let queued = s.execute(&request).unwrap();
        let result = s
            .execute(&json!({"op":"step","job":queued["downloads"][0]["job"]}))
            .unwrap();
        assert_eq!(result["downloads"][0]["status"], "failed");
        assert!(s
            .execute(&json!({"op":"offlineDetail","key":"whole","id":"a"}))
            .is_err());
        assert_eq!(result["downloads"][0]["done"], 0);
    }
}

fn check_no_plan(s: &SourceShelf) {
    let backup = s.execute(&json!({"op":"backupExport","host":{}})).unwrap();
    let content: Value = serde_json::from_str(backup["content"].as_str().unwrap()).unwrap();
    // Like Android, the v1 portable format stores source chapters only.
    assert_eq!(content["downloads"], json!([]));
}

#[test]
fn resume_checks_the_offset_and_strong_entity_tag_after_restart() {
    use std::sync::atomic::{AtomicUsize, Ordering};
    let split = BOOK.len() / 3;
    for (etag, start, expected) in [
        ("\"edition1\"", split, 1),
        ("\"changed\"", split, 2),
        ("\"edition1\"", split - 1, 1),
    ] {
        let (dir, s) = setup(move |_, _| {
            Ok(Response::builder()
                .header("ETag", "\"edition1\"")
                .header("Content-Length", BOOK.len())
                .body(BOOK[..split].to_vec())
                .unwrap())
        });
        let request = archive(&s, "https://books.invalid/book");
        let queued = s.execute(&request).unwrap();
        let id = &queued["downloads"][0]["job"];
        let step = json!({"op":"step","job":id});
        let first = s.execute(&step).unwrap();
        assert_eq!(first["downloads"][0]["status"], "failed");
        assert_eq!(first["downloads"][0]["bytes"], split);
        drop(s);
        let calls = Arc::new(AtomicUsize::new(0));
        let call = calls.clone();
        let s = SourceShelf::with_adapters(
            dir.path().to_path_buf(),
            true,
            vec![42; 32],
            Arc::new(storage::FileStore(dir.path().join("registry.json"))),
            Arc::new(TestBackend(
                move |req: Request<Vec<u8>>, _: &SourceCancellation| {
                    if call.fetch_add(1, Ordering::SeqCst) == 0 {
                        assert_eq!(req.headers()["range"], format!("bytes={split}-"));
                        Ok(Response::builder()
                            .status(206)
                            .header("ETag", etag)
                            .header(
                                "Content-Range",
                                format!("bytes {start}-{}/{}", BOOK.len() - 1, BOOK.len()),
                            )
                            .body(BOOK[start..].to_vec())
                            .unwrap())
                    } else {
                        assert!(!req.headers().contains_key("range"));
                        Ok(Response::new(BOOK.to_vec()))
                    }
                },
            )),
        )
        .unwrap();
        s.execute(&json!({"op":"resume","job":id})).unwrap();
        let result = s.execute(&step).unwrap();
        assert_eq!(calls.load(Ordering::SeqCst), expected);
        if start == split {
            assert_eq!(result["downloads"][0]["status"], "complete", "{result}");
            assert_eq!(result["downloads"].as_array().unwrap().len(), 2);
            let blobs = std::fs::read_dir(dir.path().join("personal"))
                .unwrap()
                .flatten()
                .filter(|p| p.file_name().to_string_lossy().starts_with("page_"))
                .count();
            assert_eq!(blobs, 4);
        } else {
            assert_eq!(result["downloads"][0]["status"], "failed");
        }
    }
}

#[test]
fn cancellation_invalidates_an_inflight_archive_before_it_can_publish() {
    let (sent, recv) = mpsc::channel();
    let (dir, s) = setup(move |_, token| {
        sent.send(()).unwrap();
        for _ in 0..250 {
            if token.is_cancelled() {
                return Ok(Response::new(BOOK.to_vec()));
            }
            thread::sleep(Duration::from_millis(10));
        }
        panic!("archive stream was not cancelled");
    });
    let queued = s
        .execute(&archive(&s, "https://books.invalid/book"))
        .unwrap();
    let id = &queued["downloads"][0]["job"];
    let step = json!({"op":"step","job":id});
    let reader = s.clone();
    let work = thread::spawn(move || reader.execute(&step).unwrap());
    recv.recv_timeout(Duration::from_secs(5)).unwrap();
    s.execute(&json!({"op":"cancelDownload","job":id})).unwrap();
    assert_eq!(work.join().unwrap()["downloads"], json!([]));
    assert_eq!(
        std::fs::read_dir(dir.path().join("personal"))
            .unwrap()
            .count(),
        1
    );
}

#[test]
fn source_replacement_invalidates_a_selected_archive_without_opening_a_url() {
    let (_dir, s) = setup(|_, _| panic!("stale source opened a connection"));
    let mut req = archive(&s, "https://books.invalid/book");
    req["scriptDigest"] = json!("a".repeat(64));
    assert!(s.execute(&req).is_err());
    assert_eq!(
        s.execute(&json!({"op":"library"})).unwrap()["downloads"],
        json!([])
    );
}

#[test]
fn v1_backups_exclude_archive_ids_and_synthetic_chapter_ids() {
    let (_dir, s) = setup(|_, _| Ok(Response::new(BOOK.to_vec())));
    let queued = s
        .execute(&archive(&s, "https://books.invalid/book"))
        .unwrap();
    check_no_plan(&s);
    s.execute(&json!({"op":"step","job":queued["downloads"][0]["job"]}))
        .unwrap();
    check_no_plan(&s);
}

#[test]
fn repairing_a_damaged_archive_chapter_does_not_duplicate_its_neighbors() {
    let (dir, s) = setup(|_, _| Ok(Response::new(BOOK.to_vec())));
    let queued = s
        .execute(&archive(&s, "https://books.invalid/book"))
        .unwrap();
    let state = s
        .execute(&json!({"op":"step","job":queued["downloads"][0]["job"]}))
        .unwrap();
    let second = &state["downloads"][1];
    let file = text(&second["book"], "cover")
        .strip_prefix("offline:")
        .unwrap();
    std::fs::remove_file(dir.path().join("personal").join(format!("page_{file}"))).unwrap();
    let info = s
        .execute(&json!({"op":"offlineDetail","key":"whole","id":"a"}))
        .unwrap();
    assert_eq!(info["chapters"].as_array().unwrap().len(), 1);
    let resumed = s
        .execute(&json!({"op":"resume","job":second["job"]}))
        .unwrap();
    assert_eq!(resumed["downloads"][1]["archive"], true);
    let repaired = s
        .execute(&json!({"op":"step","job":second["job"]}))
        .unwrap();
    assert_eq!(repaired["downloads"].as_array().unwrap().len(), 2);
    assert_eq!(repaired["downloads"][0], state["downloads"][0]);
    assert_eq!(repaired["downloads"][1]["chapter"], second["chapter"]);
    assert_eq!(repaired["downloads"][1]["status"], "complete");
    assert_eq!(
        std::fs::read_dir(dir.path().join("personal"))
            .unwrap()
            .count(),
        5
    );
}
