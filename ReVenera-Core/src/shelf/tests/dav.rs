use super::*;
use std::sync::atomic::{AtomicUsize, Ordering};

const URL: &str = "https://dav.invalid/one/ReVenera.json";
const SAMPLE: &str = include_str!("../../../../protocol/library/v1/reading.json");

fn pull(s: &SourceShelf) -> Value {
    s.execute(&json!({"op":"syncPull","url":URL,"username":"reader"}))
        .unwrap()
}

fn merge(s: &SourceShelf, remote: &Value, exclude: Value) -> Value {
    let mut request = json!({"op":"backupInspect","content":remote["content"],"exclude":exclude});
    let info = s.execute(&request).unwrap();
    request["op"] = json!("backupApply");
    request["revision"] = info["revision"].clone();
    request["localMap"] = json!({"chapters.cbz":"new.cbz"});
    s.execute(&request).unwrap();
    let mut host = info["host"].clone();
    host["local"][0]["id"] = json!("new.cbz");
    let export = s
        .execute(&json!({"op":"backupExport","host":host,"exclude":exclude}))
        .unwrap();
    json!({"op":"syncPush","url":URL,"username":"reader","etag":remote["etag"],"content":export["content"],"exclude":exclude})
}

#[test]
fn conditional_put_checks_applied_document_against_actual_export_before_sending() {
    let sent = Arc::new(AtomicUsize::new(0));
    let count = sent.clone();
    let (_d, s) = setup(move |req, _| {
        if req.method() == "PUT" {
            count.fetch_add(1, Ordering::Relaxed);
        }
        Ok(Response::builder()
            .header("ETag", "\"v1\"")
            .body(SAMPLE.as_bytes().to_vec())
            .unwrap())
    });
    let mut request = merge(&s, &pull(&s), json!([]));
    let mut changed: Value = serde_json::from_str(request["content"].as_str().unwrap()).unwrap();
    changed["downloads"] = json!([]);
    request["content"] = json!(changed.to_string());
    assert_eq!(s.execute(&request), Err("conflict"));
    assert_eq!(sent.load(Ordering::Relaxed), 0);
    let request = merge(&s, &pull(&s), json!([]));
    // Refreshing a view can cancel unrelated foreground image loads.
    s.cancel(String::new());
    s.execute(&request).unwrap();
    assert_eq!(s.execute(&request), Err("conflict"));
    assert_eq!(sent.load(Ordering::Relaxed), 1);
}

#[test]
fn url_account_version_scope_and_commit_are_all_bound_to_a_single_remote_review() {
    let (_d, s) = setup(move |req, _| {
        assert_eq!(
            req.method(),
            "GET",
            "unexpected upload of an incomplete or stale library"
        );
        Ok(Response::builder()
            .header("ETag", "\"v1\"")
            .body(SAMPLE.as_bytes().to_vec())
            .unwrap())
    });
    for (key, replacement) in [
        ("url", json!("https://dav.invalid/another/ReVenera.json")),
        ("username", json!("another-reader")),
        ("etag", json!("\"v2\"")),
        ("exclude", json!(["pictures"])),
    ] {
        let request = merge(&s, &pull(&s), json!([]));
        let mut changed = request.clone();
        changed[key] = replacement;
        assert_eq!(s.execute(&changed), Err("conflict"));
        assert_eq!(s.execute(&request), Err("conflict"));
    }
    let request = merge(&s, &pull(&s), json!(["downloads"]));
    assert_eq!(s.execute(&request), Err("conflict"));
    let request = merge(&s, &pull(&s), json!([]));
    s.cancel("@sync".into());
    assert_eq!(s.execute(&request), Err("conflict"));
    let mut another = pull(&s);
    another["content"] = json!(format!("{} ", another["content"].as_str().unwrap()));
    let request = merge(&s, &another, json!([]));
    assert_eq!(s.execute(&request), Err("conflict"));
    let read = pull(&s);
    let inspect = s
        .execute(&json!({"op":"backupInspect","content":read["content"]}))
        .unwrap();
    s.execute(&json!({"op":"folder","folder":"unrelated edit"}))
        .unwrap();
    assert_eq!(
        s.execute(
            &json!({"op":"backupApply","revision":inspect["revision"],"content":read["content"]})
        ),
        Err("conflict")
    );
    assert_eq!(s.execute(&request), Err("conflict"));
}

#[test]
fn server_conflict_consumes_the_review_and_never_retries_as_an_unconditional_put() {
    let sent = Arc::new(AtomicUsize::new(0));
    let count = sent.clone();
    let (_d, s) = setup(move |req, _| {
        if req.method() == "GET" {
            return Ok(Response::builder()
                .header("ETag", "\"v1\"")
                .body(SAMPLE.as_bytes().to_vec())
                .unwrap());
        }
        assert_eq!(req.headers()["if-match"], "\"v1\"");
        assert!(!req.headers().contains_key("if-none-match"));
        count.fetch_add(1, Ordering::Relaxed);
        Ok(Response::builder().status(412).body(vec![]).unwrap())
    });
    // Excluding an empty category should not block updating this file.
    let request = merge(&s, &pull(&s), json!(["pictures"]));
    assert_eq!(s.execute(&request), Err("conflict"));
    assert_eq!(s.execute(&request), Err("conflict"));
    assert_eq!(sent.load(Ordering::Relaxed), 1);
}

#[test]
fn ambiguous_server_revisions_and_lossy_documents_never_authorize_replacement() {
    for (tags, duplicated) in [
        (vec![], false),
        (vec!["W/\"v1\""], false),
        (vec!["\"v1\"", "\"v2\""], false),
        (vec!["\"v1\""], true),
    ] {
        let mut remote: Value = serde_json::from_str(SAMPLE).unwrap();
        if duplicated {
            let same = remote["downloads"][0].clone();
            remote["downloads"].as_array_mut().unwrap().push(same);
        }
        let (_d, s) = setup(move |req, _| {
            assert_eq!(req.method(), "GET");
            let mut response = Response::builder();
            for tag in &tags {
                response = response.header("ETag", *tag);
            }
            Ok(response.body(remote.to_string().into_bytes()).unwrap())
        });
        let remote = pull(&s);
        assert_eq!(remote["etag"], "");
        let preview = s
            .execute(&json!({"op":"backupInspect","content":remote["content"]}))
            .unwrap();
        assert_eq!(preview["omitsData"], duplicated);
        assert_eq!(preview["skipped"], usize::from(duplicated));
        let mut request = merge(&s, &remote, json!([]));
        request["etag"] = json!("\"v1\"");
        assert_eq!(s.execute(&request), Err("conflict"));
    }
}

#[test]
fn losing_either_volume_after_import_cannot_issue_a_put() {
    const MULTI: &str = include_str!("../../../../protocol/library/v1/multi-chapter.json");
    let (_dir, s) = setup(move |req, _| {
        assert_eq!(
            req.method(),
            "GET",
            "a missing chapter must block PUT before transport"
        );
        Ok(Response::builder()
            .header("ETag", "\"two\"")
            .body(MULTI.as_bytes().to_vec())
            .unwrap())
    });
    for missing in [0, 1] {
        let remote = pull(&s);
        let mut req = json!({"op":"backupInspect", "content":remote["content"]});
        let preview = s.execute(&req).unwrap();
        assert_eq!(preview["summary"]["online"], 2);
        assert_eq!(preview["skipped"], 0);
        req["op"] = json!("backupApply");
        req["revision"] = preview["revision"].clone();
        s.execute(&req).unwrap();
        let mut host = preview["host"].clone();
        host["online"].as_array_mut().unwrap().remove(missing);
        let export = s
            .execute(&json!({"op":"backupExport","host":host}))
            .unwrap();
        let put = json!({"op":"syncPush","url":URL,"username":"reader","etag":remote["etag"],"content":export["content"]});
        assert_eq!(s.execute(&put), Err("conflict"));
    }
}

#[test]
fn legacy_reads_without_a_portable_chapter_keep_the_original_remote_copy() {
    let mut sample: Value = serde_json::from_str(SAMPLE).unwrap();
    sample["host"]["online"][0]["android"] = json!({
        "key":"f5_a", "id":"007", "title":"风眼", "eid":"e/2", "ep":1,
        "group":2, "groupName":"下卷", "read":"2-1,1-1"
    });
    let mut represented = sample.clone();
    represented["host"]["online"][0]["android"]["read"] =
        json!(crate::reader_mark_id(Some("e/2".into()), Some(2), Some("下卷".into())).unwrap());
    let (_dir, s) = setup(move |req, _| {
        assert_eq!(req.method(), "GET");
        Ok(Response::builder()
            .header("ETag", "\"one\"")
            .body(sample.to_string().into_bytes())
            .unwrap())
    });
    let remote = pull(&s);
    assert_eq!(remote["etag"], "");
    let inspect = |content: &Value| {
        s.execute(&json!({"op":"backupInspect","content":content}))
            .unwrap()
    };
    let plan = inspect(&remote["content"]);
    assert_eq!(plan["summary"]["online"], 1);
    assert_eq!(plan["androidOnly"], 1);
    assert_eq!(plan["omitsData"], true);
    let full = inspect(&json!(represented.to_string()));
    assert_eq!(full["androidOnly"], 0);
    assert_eq!(full["omitsData"], false);
    let mut req = merge(&s, &remote, json!([]));
    req["etag"] = json!("\"one\"");
    assert_eq!(s.execute(&req), Err("conflict"));
}
