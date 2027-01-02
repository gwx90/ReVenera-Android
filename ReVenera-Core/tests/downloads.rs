use revenera_core::{
    download_archive_plan, download_block_size, download_checkpoint, download_complete,
    download_keep_file, download_order, download_transition, DownloadRow,
};

fn row(id: &str, status: &str) -> DownloadRow {
    DownloadRow {
        id: id.into(),
        status: status.into(),
    }
}

#[test]
fn both_hosts_share_queue_priority_without_resuming_a_paused_job() {
    for labels in [
        ["QUEUED", "RUNNING", "PAUSED", "ERROR"],
        ["queued", "running", "paused", "failed"],
    ] {
        let jobs = || {
            vec![
                row("first", labels[0]),
                row("active", labels[1]),
                row("held", labels[2]),
                row("last", labels[0]),
                row("error", labels[3]),
                row("done", "complete"),
            ]
        };
        let o = download_order(jobs(), Some("last".into())).unwrap();
        assert_eq!(
            o.ordered,
            ["last", "first", "active", "held", "error", "done"]
        );
        assert_eq!(o.queued_jobs, ["last", "first"]);
        let o = download_order(jobs(), Some("held".into())).unwrap();
        assert_eq!(o.ordered[0], "held");
        assert_eq!(o.queued_jobs, ["first", "last"]);
        assert!(download_order(jobs(), Some("deleted".into())).is_none());
        assert!(download_order(jobs(), Some("done".into())).is_none());
        assert!(download_order(vec![row("a", labels[2]), row("a", labels[0])], None).is_none());
    }
}

#[test]
fn restarting_and_retrying_only_run_live_work() {
    let act = |status: &str, op: &str| download_transition(status.into(), op.into());
    for (before, op, after) in [
        ("QUEUED", "start", "RUNNING"),
        ("RUNNING", "fail", "ERROR"),
        ("ERROR", "resume", "QUEUED"),
        ("RUNNING", "recover", "QUEUED"),
        ("queued", "pause", "paused"),
        ("paused", "resume", "queued"),
        ("failed", "resume", "queued"),
        ("running", "publish", "complete"),
        ("complete", "cancelDownload", "removed"),
    ] {
        assert_eq!(act(before, op).as_deref(), Some(after));
    }
    for status in ["complete", "paused", "failed", "PAUSED", "ERROR", "bogus"] {
        for op in ["start", "publish", "fail", "recover"] {
            assert_eq!(act(status, op), None);
        }
    }
    assert_eq!(act("ERROR", "pause"), None);
    assert_eq!(act("complete", "resume"), None);
    assert_eq!(act("QUEUED", "resume"), None);
    assert!(download_complete(5_000_000_000, 5_000_000_000));
    for (done, total) in [(0, 0), (-1, -1), (1, 2), (3, 2), (1, 0)] {
        assert!(!download_complete(done, total));
    }
}

#[test]
fn checkpoints_are_order_sensitive_do_not_leak_urls_and_read_the_old_digest() {
    use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
    use sha2::{Digest, Sha256};
    let urls = vec![
        "https://example.invalid/1?token=private".into(),
        "002".to_owned(),
    ];
    let old = urls
        .iter()
        .map(|s| URL_SAFE_NO_PAD.encode(Sha256::digest(s.as_bytes())))
        .collect::<String>();
    let old = URL_SAFE_NO_PAD.encode(Sha256::digest(old.as_bytes()));
    let same = download_checkpoint(urls.clone(), Some(old.clone())).unwrap();
    assert!(same.reuse);
    assert_eq!(same.signature, old);
    assert!(!same.signature.contains("private"));
    let next = download_checkpoint(urls.into_iter().rev().collect(), Some(old)).unwrap();
    assert!(!next.reuse);
    assert_ne!(same.signature, next.signature);
    assert!(download_checkpoint(vec![], None).is_none());
    assert!(download_checkpoint(vec!["".into()], None).is_none());
}

#[test]
fn archive_ranges_require_a_valid_identity_and_written_offsets() {
    const MIB: i64 = 1 << 20;
    let plan = |size, tag: &str, saved| {
        download_archive_plan(
            size,
            "https://a.invalid/b".into(),
            "https://cdn.invalid/c".into(),
            tag.into(),
            saved,
        )
    };
    assert_eq!(download_block_size(512 * MIB), 16 * MIB);
    assert_eq!(download_block_size(512 * MIB + 1), 32 * MIB);
    assert_eq!(download_block_size(1024 * MIB + 1), 64 * MIB);
    let size = 16 * MIB + 3;
    let tag = "\"a,b\"";
    let p = plan(size, tag, vec![]).unwrap();
    assert_eq!(p.block, 16 * MIB);
    assert_eq!(p.offsets, [0, 0]);
    let saved = vec![p.signature, "3".into(), "2".into()];
    assert_eq!(plan(size, tag, saved.clone()).unwrap().offsets, [3, 2]);
    assert_eq!(plan(size, "\"b\"", saved.clone()).unwrap().offsets, [0, 0]);
    let mut invalid = saved;
    invalid[2] = "4".into();
    assert_eq!(plan(size, tag, invalid).unwrap().offsets, [3, 0]);
    for invalid in ["", "W/\"a\"", "\"a\",\"b\"", "\"bad tag\""] {
        assert!(plan(size, invalid, vec![]).is_none());
    }
    for invalid in [0, -1, 8192 * MIB + 1] {
        assert!(plan(invalid, tag, vec![]).is_none());
    }
}

#[test]
fn interrupted_work_keeps_only_renamed_pages_plans_and_archive_checkpoints() {
    let keep = |name: &str, complete| download_keep_file(name.into(), complete);
    for name in [
        "pages-0/",
        "pages-0/plan",
        "pages-0/0",
        "pages-4/2",
        "images.json",
        "cover",
    ] {
        assert!(keep(name, false));
    }
    for name in [
        "book",
        "images.tmp",
        "archive.offsets.tmp",
        "pages-3/0.part",
        "pages-0/../1",
        "pages--1/0",
        "pages-0/-1",
    ] {
        assert!(!keep(name, false));
    }
    for name in ["archive.part", "archive.offsets"] {
        assert!(keep(name, false));
        assert!(!keep(name, true));
    }
    for name in ["archive.zip", "archive.complete"] {
        assert!(keep(name, true));
        assert!(!keep(name, false));
    }
}

#[cfg(feature = "shelf")]
mod shelf {
    use revenera_core::SourceShelf;
    use serde_json::{json, Value};
    use std::fs;

    fn ok(s: &SourceShelf, req: Value) -> Value {
        let result: Value = serde_json::from_str(&s.perform(req.to_string())).unwrap();
        assert_eq!(result["ok"], true, "{}", result["error"]);
        result["data"].clone()
    }

    #[test]
    fn resume_repairs_a_damaged_checkpoint_before_publishing_and_redelivery_is_a_noop() {
        let root = tempfile::tempdir().unwrap();
        let open =
            || SourceShelf::new(root.path().display().to_string(), true, vec![7; 32]).unwrap();
        let s = open();
        let script = include_str!("../../protocol/source/v1/browse.js");
        let v = ok(&s, json!({"op":"prepare","script":script}));
        ok(&s, json!({"op":"commit","ticket":v["ticket"]}));
        let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
        let state = ok(
            &s,
            json!({"op":"enqueue","book":detail["book"],"chapters":detail["chapters"]}),
        );
        let first = &state["downloads"][0]["job"];
        let second = &state["downloads"][1]["job"];
        let state = ok(&s, json!({"op":"prioritize","job":second}));
        assert_eq!(state["queuedJobs"], json!([second, first]));
        let step = json!({"op":"step","job":second});
        ok(&s, step.clone());
        let state = ok(&s, json!({"op":"pause","job":second}));
        assert_eq!(state["queuedJobs"], json!([first]));
        drop(s);
        let files = || {
            fs::read_dir(root.path().join("personal"))
                .unwrap()
                .flatten()
                .filter(|e| e.file_name().to_string_lossy().starts_with("page_"))
                .map(|e| e.path())
                .collect::<Vec<_>>()
        };
        let pages = files();
        assert_eq!(pages.len(), 1);
        let mut bad = fs::read(&pages[0]).unwrap();
        bad[0] ^= 255;
        fs::write(&pages[0], bad).unwrap();
        let s = open();
        let state = ok(&s, json!({"op":"library"}));
        assert_eq!(state["queuedJobs"], json!([first]));
        let state = ok(&s, json!({"op":"resume","job":second}));
        assert_eq!(state["queuedJobs"], json!([second, first]));
        let state = ok(&s, step.clone());
        assert_eq!(state["downloads"][0]["status"], "queued");
        assert_eq!(state["downloads"][0]["done"], 1);
        assert!(!pages[0].exists());
        let state = ok(&s, step.clone());
        assert_eq!(state["downloads"][0]["status"], "complete");
        assert_eq!(state["queuedJobs"], json!([first]));
        assert_eq!(files().len(), 2);
        drop(s);
        let s = open();
        let repeated = ok(&s, step);
        assert_eq!(repeated["revision"], state["revision"]);
        assert_eq!(repeated["downloads"], state["downloads"]);
        assert_eq!(files().len(), 2);
        let pages = ok(
            &s,
            json!({"op":"offlinePages","key":"f5_a","id":"007","chapter":"e/2","group":"下卷"}),
        );
        for image in pages["images"].as_array().unwrap() {
            assert!(ok(&s, json!({"op":"image","key":"f5_a","url":image}))["bytes"].is_string());
        }
        ok(&s, json!({"op":"cancelDownload","job":second}));
        assert!(files().is_empty());
    }

    #[test]
    fn an_offline_lookup_that_invalidates_a_pending_page_also_invalidates_its_cursor() {
        let root = tempfile::tempdir().unwrap();
        let s = SourceShelf::new(root.path().display().to_string(), true, vec![7; 32]).unwrap();
        let script = include_str!("../../protocol/source/v1/browse.js");
        let v = ok(&s, json!({"op":"prepare","script":script}));
        ok(&s, json!({"op":"commit","ticket":v["ticket"]}));
        let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
        let state = ok(
            &s,
            json!({"op":"enqueue","book":detail["book"],"chapters":detail["chapters"]}),
        );
        let id = &state["downloads"][0]["job"];
        let step = json!({"op":"step","job":id});
        ok(&s, step.clone());
        let page = fs::read_dir(root.path().join("personal"))
            .unwrap()
            .flatten()
            .find(|e| e.file_name().to_string_lossy().starts_with("page_"))
            .unwrap();
        fs::remove_file(page.path()).unwrap();
        let _ = s.perform(json!({"op":"offlineDetail","key":"f5_a","id":"007"}).to_string());
        let state = ok(&s, json!({"op":"library"}));
        assert_eq!(state["downloads"][0]["error"], "missing_page");
        ok(&s, json!({"op":"resume","job":id}));
        ok(&s, step.clone());
        let state = ok(&s, step);
        assert_eq!(state["downloads"][0]["status"], "complete");
    }
}
