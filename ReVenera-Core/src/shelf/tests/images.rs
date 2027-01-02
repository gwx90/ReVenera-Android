use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use std::sync::atomic::{AtomicUsize, Ordering};

fn png() -> Vec<u8> {
    STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAFUlEQVR4nGP4z8DAAMIM////h5L/AU7GCPiowcu0AAAAAElFTkSuQmCC").unwrap()
}

fn script(s: &SourceShelf, key: &str, comic: &str) {
    let source = format!(
        r#"class Pictures extends ComicSource {{
        key="{key}"; name="Pictures"; version="1.0.0";
        search={{load: () => ({{comics:[{{id:"007",title:"Book",cover:"cover.007"}}]}})}};
        comic={{loadEp: () => ({{images:["opaque"]}}), {comic}}}
    }}"#
    );
    let preview = s.execute(&json!({"op":"prepare","script":source})).unwrap();
    s.execute(&json!({"op":"commit","ticket":preview["ticket"],"origins":["https://img.invalid"]}))
        .unwrap();
}

fn request(s: &SourceShelf, key: &str, episode: &str) -> Value {
    let page = s
        .execute(&json!({"op":"pages","key":key,"id":"007","chapter":episode}))
        .unwrap();
    assert!(!page.to_string().contains("opaque"));
    json!({"op":"image","key":key,"url":page["images"][0]})
}

#[test]
fn scripted_post_retries_only_with_fresh_callback_and_processes_bytes_before_decoding() {
    let attempts = Arc::new(AtomicUsize::new(0));
    let count = attempts.clone();
    let (_dir, s) = setup(move |req, _| {
        assert_eq!(req.method(), "POST");
        assert_eq!(req.uri().host(), Some("img.invalid"));
        assert!(!req.headers().contains_key("host"));
        match count.fetch_add(1, Ordering::Relaxed) {
            0 => {
                assert_eq!(req.uri().path(), "/fail");
                assert_eq!(req.headers()["content-type"], "application/json");
                assert_eq!(req.headers()["x-source"], "custom");
                let data: Value = serde_json::from_slice(req.body()).unwrap();
                assert_eq!(data, json!({"cid":"007","eid":"01","key":"opaque"}));
                Ok(Response::builder().status(503).body(vec![]).unwrap())
            }
            1 => {
                assert_eq!(req.uri().path(), "/retry");
                assert_eq!(req.body(), &[7, 9]);
                Ok(Response::new([vec![42], png()].concat()))
            }
            _ => panic!("POST without an explicit replacement request"),
        }
    });
    script(
        &s,
        "pictures",
        r#"onImageLoad: (key,cid,eid) => ({
        url: "https://img.invalid/fail", method:"post", data:{key,cid,eid},
        headers:{"X-Source":"custom","Host":"other.invalid"},
        onResponse: () => { throw Error("stale") },
        onLoadFailed: async () => ({
            url:"//img.invalid/retry",method:"POST",data:new Uint8Array([1,7,9]).subarray(1),
            onResponse: async bytes => new Uint8Array(bytes).subarray(1)
        })
    })"#,
    );
    let result = s.execute(&request(&s, "pictures", "01")).unwrap();
    assert_eq!(result, json!({"bytes":STANDARD.encode(png())}));
    assert_eq!(attempts.load(Ordering::Relaxed), 2);
}

#[test]
fn two_tickets_can_share_pixels_but_a_different_source_chapter_or_session_cannot() {
    let attempts = Arc::new(AtomicUsize::new(0));
    let count = attempts.clone();
    let (_dir, s) = setup(move |_, _| {
        count.fetch_add(1, Ordering::Relaxed);
        Ok(Response::new(png()))
    });
    for key in ["one", "two"] {
        script(
            &s,
            key,
            r#"onImageLoad: () => ({url:"https://img.invalid/page"})"#,
        );
    }
    let first = request(&s, "one", "A");
    let second = request(&s, "one", "A");
    assert_ne!(first, second);
    s.execute(&first).unwrap();
    s.execute(&second).unwrap();
    assert_eq!(attempts.load(Ordering::Relaxed), 1);
    let other = request(&s, "two", "A");
    s.execute(&other).unwrap();
    s.execute(&request(&s, "one", "B")).unwrap();
    assert_eq!(attempts.load(Ordering::Relaxed), 3);
    s.execute(&json!({"op":"logout","key":"one"})).unwrap();
    assert_eq!(s.execute(&first), Err("stale"));
    s.execute(&other).unwrap();
    assert_eq!(attempts.load(Ordering::Relaxed), 3);
    s.execute(&request(&s, "one", "A")).unwrap();
    assert_eq!(attempts.load(Ordering::Relaxed), 4);
}

#[test]
fn retry_cannot_leave_the_approved_origin_or_repeat_indefinitely() {
    let attempts = Arc::new(AtomicUsize::new(0));
    let count = attempts.clone();
    let (_dir, s) = setup(move |req, _| {
        assert_eq!(req.uri().host(), Some("img.invalid"));
        count.fetch_add(1, Ordering::Relaxed);
        Ok(Response::builder().status(500).body(vec![]).unwrap())
    });
    script(
        &s,
        "retries",
        r#"onImageLoad: function next(){return {
        url:"https://img.invalid/broken",onLoadFailed:next
    }}"#,
    );
    assert_eq!(s.execute(&request(&s, "retries", "1")), Err("source_error"));
    assert_eq!(attempts.load(Ordering::Relaxed), 6);
    script(
        &s,
        "foreign",
        r#"onImageLoad: () => ({
        url:"https://img.invalid/broken",onLoadFailed:()=>({url:"https://other.invalid/secret"})
    })"#,
    );
    assert_eq!(
        s.execute(&request(&s, "foreign", "1")),
        Err("invalid_origin")
    );
    assert_eq!(attempts.load(Ordering::Relaxed), 7);
}

#[test]
fn deferred_cover_uses_the_source_thumbnail_handler_and_crops_only_after_loading() {
    let attempts = Arc::new(AtomicUsize::new(0));
    let count = attempts.clone();
    let (_dir, s) = setup(move |req, _| {
        count.fetch_add(1, Ordering::Relaxed);
        assert_eq!(req.uri().path(), "/sheet");
        assert_eq!(req.headers()["x-book"], "007");
        Ok(Response::new(png()))
    });
    script(
        &s,
        "cover",
        r#"loadInfo:id=>({cover:"https://img.invalid/sheet",title:id}),
        onThumbnailLoad:url=>({url,headers:{"X-Book":"007"}})"#,
    );
    let result = s
        .execute(&json!({"op":"feed","key":"cover","kind":"search","keyword":"Book"}))
        .unwrap();
    let url = &result["comics"][0]["cover"];
    let image = s
        .execute(&json!({"op":"image","key":"cover","url":url}))
        .unwrap();
    assert_eq!(image, json!({"bytes":STANDARD.encode(png())}));
    script(
        &s,
        "cropped",
        r#"onImageLoad: key=>({url:"https://img.invalid/sheet",headers:{"X-Book":"007"}}),
        loadEp:()=>({images:["opaque@x=0-1&y=1-2","opaque@x=1-2&y=1-2"]})"#,
    );
    let urls = s
        .execute(&json!({"op":"pages","key":"cropped","id":"007","chapter":"01"}))
        .unwrap();
    for (url, pixel) in urls["images"]
        .as_array()
        .unwrap()
        .iter()
        .zip([[0, 0, 255], [255, 255, 0]])
    {
        let image = s
            .execute(&json!({"op":"image","key":"cropped","url":url}))
            .unwrap();
        let data = STANDARD.decode(text(&image, "bytes")).unwrap();
        let bitmap = image::load_from_memory(&data).unwrap().to_rgb8();
        assert_eq!(bitmap.dimensions(), (1, 1));
        assert_eq!(bitmap.get_pixel(0, 0).0, pixel);
    }
    // One fetch for the cover and one for both cells of a different source's sheet.
    assert_eq!(attempts.load(Ordering::Relaxed), 2);
}

#[test]
fn isolated_modifier_can_mix_crop_rotate_and_fill_without_exposing_a_session() {
    let (_dir, s) = setup(|_, _| Ok(Response::new(png())));
    script(
        &s,
        "drawing",
        r#"onImageLoad: () => ({url:"https://img.invalid/sheet",
        modifyImage: `function modifyImage(i) {
            if (typeof __sourceExchange !== "undefined" || typeof Network !== "undefined" ||
                typeof ComicSource !== "undefined" || typeof sendMessage !== "undefined") throw Error()
            const rotated = i.copyRange(0, 0, i.width, i.height).copyAndRotate90()
            const out = Image.empty(rotated.width, rotated.height)
            out.fillImageAt(0, 0, rotated)
            out.fillImageRangeAt(0, 0, i, 1, 1, 1, 1)
            return out
        }`})"#,
    );
    let image = s.execute(&request(&s, "drawing", "01")).unwrap();
    let bytes = STANDARD.decode(text(&image, "bytes")).unwrap();
    let bitmap = image::load_from_memory(&bytes).unwrap().to_rgb8();
    assert_eq!(bitmap.dimensions(), (3, 2));
    assert_eq!(bitmap.get_pixel(0, 0).0, [255, 255, 0]); // overwritten yellow
    assert_eq!(bitmap.get_pixel(1, 0).0, [0, 0, 255]); // rotated blue
    assert_eq!(bitmap.get_pixel(2, 0).0, [255, 0, 0]); // rotated red
}

#[test]
fn modifiers_cannot_allocate_huge_surfaces_or_read_outside_the_source() {
    let (_dir, s) = setup(|_, _| Ok(Response::new(png())));
    for (body, reason) in [
        ("Image.empty(100000,100000)", "limit"),
        ("i.copyRange(1,0,2,3)", "source_error"),
        ("i.copyRange(4294967295,1,2,1)", "source_error"),
        ("Image.empty(0,1)", "limit"),
    ] {
        script(
            &s,
            "invalid",
            &format!(
                r#"onImageLoad: () => ({{url:"https://img.invalid/sheet",
            modifyImage: "function modifyImage(i) {{ return {body} }}"}})"#
            ),
        );
        assert_eq!(s.execute(&request(&s, "invalid", "01")), Err(reason));
    }
}

#[test]
fn a_script_session_change_revokes_old_pictures_but_publishes_the_new_cover_and_pages() {
    let (_dir, s) = setup(|_, _| Ok(Response::new(png())));
    script(
        &s,
        "turn",
        r#"
        onImageLoad: () => ({url:"https://img.invalid/page"}),
        onThumbnailLoad: () => ({url:"https://img.invalid/cover"}),
        loadEp: (id,chapter)=>{
            this.saveData("lastChapter", chapter)
            if (chapter === "sign-in") this.saveData("account", "new")
            return {images:["opaque"]}
        },
        loadInfo: id=>{
            this.saveData("_localStorage", {branch:"second"})
            return {title:"Book",cover:"sheet"}
        }"#,
    );
    let original = request(&s, "turn", "A");
    s.execute(&original).unwrap();
    // A script's ordinary counters/data must not disturb other source users.
    let unrelated = request(&s, "turn", "B");
    s.execute(&original).unwrap();
    let recent = request(&s, "turn", "sign-in");
    assert_eq!(s.execute(&original), Err("stale"));
    assert_eq!(s.execute(&unrelated), Err("stale"));
    s.execute(&recent).unwrap();
    let book = s
        .execute(&json!({"op":"detail","key":"turn","id":"007"}))
        .unwrap();
    assert_eq!(s.execute(&recent), Err("stale"));
    s.execute(&json!({"op":"image","key":"turn","url":book["book"]["cover"]}))
        .unwrap();
}

#[test]
fn the_image_which_changes_account_cannot_seed_the_new_accounts_cache() {
    let (_dir, s) = setup(|_, _| Ok(Response::new(png())));
    script(
        &s,
        "privacy",
        r#"onImageLoad: () => {
        this.saveData("account","other")
        return {url:"https://img.invalid/page"}
    }"#,
    );
    let old = request(&s, "privacy", "A");
    assert_eq!(s.execute(&old), Err("stale"));
    assert_eq!(s.execute(&old), Err("stale"));
    s.execute(&request(&s, "privacy", "A")).unwrap();
}

#[test]
fn unrelated_progress_keeps_inflight_pixels_but_switched_accounts_discard_them() {
    let (ready, started) = mpsc::channel();
    let (release, wait) = mpsc::channel();
    let wait = Mutex::new(wait);
    let (_dir, s) = setup(move |_, _| {
        ready.send(()).unwrap();
        wait.lock()
            .unwrap()
            .recv_timeout(Duration::from_secs(10))
            .unwrap();
        Ok(Response::new(png()))
    });
    script(
        &s,
        "parallel",
        r#"onImageLoad:()=>({url:"https://img.invalid/page"}),
        loadEp: (id,chapter)=>{
            this.saveData("reading", chapter)
            if (chapter === "switch") this.saveData("account","updated")
            return {images:["opaque"]}
        }"#,
    );
    for (chapter, other) in [("A", "B"), ("C", "switch")] {
        let image = request(&s, "parallel", chapter);
        let worker = s.clone();
        let slow = thread::spawn(move || worker.execute(&image));
        started.recv_timeout(Duration::from_secs(10)).unwrap();
        request(&s, "parallel", other);
        release.send(()).unwrap();
        let result = slow.join().unwrap();
        if other == "switch" {
            assert_eq!(result, Err("cancelled"));
        } else {
            result.unwrap();
        }
    }
}
