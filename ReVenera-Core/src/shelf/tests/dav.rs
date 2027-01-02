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
    s.execute(&request).unwrap();
    assert_eq!(s.execute(&request), Err("conflict"));
    assert_eq!(sent.load(Ordering::Relaxed), 1);
}
