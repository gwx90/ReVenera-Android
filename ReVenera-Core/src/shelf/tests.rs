mod archives;
mod dav;
mod favorites;
mod images;

use super::*;
use std::{sync::mpsc, thread, time::Duration};
use ureq::http::{Request, Response};

struct TestBackend<F>(F);
impl<F> Backend for TestBackend<F>
where
    F: Fn(Request<Vec<u8>>, &SourceCancellation) -> Result<Response<Vec<u8>>> + Send + Sync,
{
    fn send(&self, req: Request<Vec<u8>>, token: &SourceCancellation) -> Result<Response<Vec<u8>>> {
        self.0(req, token)
    }
}
fn setup<F>(f: F) -> (tempfile::TempDir, Arc<SourceShelf>)
where
    F: Fn(Request<Vec<u8>>, &SourceCancellation) -> Result<Response<Vec<u8>>>
        + Send
        + Sync
        + 'static,
{
    let dir = tempfile::tempdir().unwrap();
    let s = SourceShelf::with_adapters(
        dir.path().to_path_buf(),
        true,
        vec![42; 32],
        Arc::new(storage::FileStore(dir.path().join("registry.json"))),
        Arc::new(TestBackend(f)),
    )
    .unwrap();
    (dir, s)
}
fn reply(body: &str) -> Result<Response<Vec<u8>>> {
    Ok(Response::new(body.as_bytes().to_vec()))
}
fn install(s: &SourceShelf, req: Value) -> Value {
    let preview = s.execute(&req).unwrap();
    s.execute(&json!({"op":"commit","ticket":preview["ticket"]}))
        .unwrap()
}

#[test]
fn komga_uses_the_confirmed_base_path_and_validates_login_before_publishing() {
    let (dir, s) = setup(|req, _| {
        assert_eq!(req.uri().host(), Some("komga.invalid"));
        assert_eq!(req.uri().port_u16(), Some(8443));
        if req.headers()["authorization"] != "Basic cmVhZGVyOnBhc3M=" {
            return Ok(Response::builder().status(401).body(vec![]).unwrap());
        }
        match (req.method().as_str(), req.uri().path()) {
            ("GET", "/base/api/v2/users/me") => reply(r#"{"id":"user"}"#),
            ("GET", "/base/api/v1/series/updated") => {
                reply(r#"{"content":[{"id":"002","name":"更新"}]}"#)
            }
            ("GET", "/base/api/v1/series/new") => reply(r#"[{"id":"003","name":"入库"}]"#),
            ("POST", "/base/api/v1/series/list") => {
                assert_eq!(req.body(), b"{}");
                reply(r#"{"content":[{"id":"001","name":"旅程"}],"totalPages":1}"#)
            }
            _ => Err("unsupported"),
        }
    });
    for server in [
        "http://komga.invalid",
        "https://user:secret@komga.invalid",
        "https://komga.invalid/?token=private",
    ] {
        assert_eq!(
            s.execute(&json!({"op":"prepare","builtin":"komga","server":server})),
            Err("invalid_origin")
        );
    }
    install(
        &s,
        json!({"op":"prepare","builtin":"komga","server":"https://komga.invalid:8443/base/"}),
    );
    let probe = json!({"op":"probe","key":"komga"});
    assert_eq!(s.execute(&probe), Err("login_required"));
    let rank = json!({"op":"rank","key":"komga"});
    assert_eq!(s.execute(&rank), Err("denied"));
    s.execute(&json!({"op":"grant","key":"komga","value":true}))
        .unwrap();
    assert_eq!(s.execute(&rank), Err("login_required"));
    let mut auth = json!({"op":"login","key":"komga","username":"reader","password":"wrong"});
    assert_eq!(s.execute(&auth), Err("login_failed"));
    auth["password"] = json!("pass");
    assert_eq!(s.execute(&auth).unwrap()["items"][0]["logged"], true);
    assert_eq!(
        s.execute(&probe).unwrap(),
        json!({"title":"旅程","id":"001"})
    );
    assert_eq!(s.execute(&rank).unwrap()["comics"][0]["id"], "003");
    assert_eq!(
        s.execute(&json!({"op":"rank","key":"komga","period":"updated"}))
            .unwrap()["comics"][0]["id"],
        "002"
    );
    let file = std::fs::read_to_string(dir.path().join("registry.json")).unwrap();
    assert!(!file.contains("cmVhZGVyOnBhc3M=") && !file.contains("reader"));
}

#[test]
fn catalog_relative_url_and_source_origin_policy_are_independent() {
    let (_dir, s) = setup(|req, _| match req.uri().path() {
        "/list/index.json" => {
            reply(r#"[{"name":"Online","version":"1.0.0","key":"online","fileName":"book.js"}]"#)
        }
        "/list/book.js" => reply(
            r#"class Online extends ComicSource {
            key = 'online'; name = 'Online'; version = '1.0.0';
            search = {loadNext: async () => JSON.parse((await Network.get("https://api.invalid/books")).body)}
        }"#,
        ),
        "/books" => Err("offline"),
        _ => Err("unsupported"),
    });
    let entries = s
        .execute(&json!({"op":"catalog","url":"https://catalog.invalid/list/index.json"}))
        .unwrap();
    let url = &entries[0]["url"];
    assert_eq!(url, "https://catalog.invalid/list/book.js");
    assert_eq!(
        s.execute(&json!({"op":"prepare","key":"online","url":url,"minimum":"1.0.1"})),
        Err("older_version")
    );
    let req = json!({"op":"prepare","key":"online","url":url,"minimum":"1.0.0"});
    let preview = s.execute(&req).unwrap();
    assert_eq!(preview["origins"], json!(["https://api.invalid"]));
    s.execute(
        &json!({"op":"commit","ticket":preview["ticket"],"origins":["https://api.invalid:444"]}),
    )
    .unwrap();
    let probe = json!({"op":"probe","key":"online"});
    assert_eq!(s.execute(&probe), Err("invalid_origin"));
    install(&s, req);
    assert_eq!(s.execute(&probe), Err("offline"));
}

#[test]
fn switching_source_discards_inflight_requests_even_when_the_backend_returns_success() {
    let (ready, started) = mpsc::channel();
    let (release, wait) = mpsc::channel();
    let wait = Mutex::new(wait);
    let (_dir, s) = setup(move |_, _| {
        ready.send(()).unwrap();
        wait.lock()
            .unwrap()
            .recv_timeout(Duration::from_secs(5))
            .unwrap();
        reply(r#"{"num":123,"title":"stale"}"#)
    });
    install(
        &s,
        json!({"op":"prepare","builtin":"komga","server":"https://server.invalid"}),
    );
    install(&s, json!({"op":"prepare","builtin":"xkcd"}));
    let worker = s.clone();
    let job = thread::spawn(move || worker.execute(&json!({"op":"probe","key":"xkcd"})));
    started.recv_timeout(Duration::from_secs(5)).unwrap();
    s.execute(&json!({"op":"select","key":"komga"})).unwrap();
    release.send(()).unwrap();
    assert_eq!(job.join().unwrap(), Err("cancelled"));
    assert_eq!(
        s.execute(&json!({"op":"state"})).unwrap()["selected"],
        "komga"
    );
}

#[test]
fn update_checks_only_preview_newer_versions_and_do_not_run_them() {
    let (_dir, s) = setup(|req, _| {
        match req.uri().path(){
        "/a.js"=>reply("throw new Error()\nclass Updated extends ComicSource { key='a'; name='A'; version='1.1.0' }"),
        "/b.js"=>Err("offline"),
        _=>Err("unsupported"),
    }
    });
    for key in ["a", "b"] {
        let script=format!("class Old extends ComicSource {{ key='{key}'; name='Old'; version='1.0.0'; url='https://updates.invalid/{key}.js' }}");
        install(&s, json!({"op":"prepare","script":script}));
    }
    let preview = s.execute(&json!({"op":"updates"})).unwrap();
    assert_eq!(
        preview["items"],
        json!([{"key":"a","version":"1.1.0","name":"A","url":"https://updates.invalid/a.js"}])
    );
    assert_eq!(preview["failed"], json!(["b"]));
    assert_eq!(
        s.execute(&json!({"op":"state"})).unwrap()["items"][0]["version"],
        "1.0.0"
    );
    s.execute(&json!({"op":"enable","key":"b","value":false}))
        .unwrap();
    assert_eq!(
        s.execute(&json!({"op":"updates"})).unwrap()["failed"],
        json!([])
    );
}

#[test]
#[cfg(feature = "comics")]
fn komga_routes_library_series_chapters_and_authenticated_images_under_the_same_base() {
    let (_dir, s) = setup(|req, _| {
        assert_eq!(req.uri().host(), Some("komga.invalid"));
        assert_eq!(req.uri().port_u16(), Some(8443));
        assert_eq!(req.headers()["authorization"], "Basic cmVhZGVyOnBhc3M=");
        match req.uri().path() {
            "/sub/api/v2/users/me" => reply(r#"{"id":"user"}"#),
            "/sub/api/v1/libraries" => reply(r#"[{"id":"doc","name":"文库"}]"#),
            "/sub/api/v1/series/list" => {
                assert_eq!(req.method(), "POST");
                let body: Value = serde_json::from_slice(req.body()).unwrap();
                let query = req.uri().query().unwrap();
                if body["fullTextSearch"] == "风" {
                    assert!(query.contains("page=1&size=20&sort=lastModifiedDate,desc"));
                } else {
                    assert_eq!(
                        body["condition"],
                        json!({"libraryId":{"operator":"is","value":"doc"}})
                    );
                    assert!(query.starts_with("page=0&"));
                }
                reply(
                    r#"{"content":[{"id":"007","name":"file","metadata":{"title":"航线"}}],"totalPages":3}"#,
                )
            }
            "/sub/api/v1/series/007" => reply(
                r#"{"id":"007","metadata":{"title":"航线","genres":["海洋"]},"booksMetadata":{"authors":[{"name":"林舟"}]}}"#,
            ),
            "/sub/api/v1/series/007/books" => reply(
                r#"{"content":[{"id":"10","name":"start"},{"id":"2","name":"end"},{"id":"deleted","deleted":true}]}"#,
            ),
            "/sub/api/v1/books/10/pages" => reply(r#"[{"number":1},{"number":2}]"#),
            "/sub/api/v1/books/10/pages/2" => {
                Ok(Response::builder().status(401).body(vec![]).unwrap())
            }
            "/sub/api/v1/books/10/pages/1" | "/sub/api/v1/series/007/thumbnail" => {
                use std::io::Read;
                let fixture = include_bytes!("../../../protocol/reading/chapters.cbz");
                let mut zip = zip::ZipArchive::new(std::io::Cursor::new(fixture)).unwrap();
                let mut bytes = vec![];
                zip.by_name("cover.png")
                    .unwrap()
                    .read_to_end(&mut bytes)
                    .unwrap();
                Ok(Response::new(bytes))
            }
            _ => Err("unsupported"),
        }
    });
    install(
        &s,
        json!({"op":"prepare","builtin":"komga","server":"https://komga.invalid:8443/sub/"}),
    );
    let search = json!({"op":"feed","key":"komga","kind":"search","keyword":"风","page":2,"options":["latest"]});
    assert_eq!(s.execute(&search), Err("login_required"));
    s.execute(&json!({"op":"login","key":"komga","username":"reader","password":"pass"}))
        .unwrap();
    let entry = s
        .execute(&json!({"op":"browseInfo","key":"komga"}))
        .unwrap();
    assert_eq!(entry["categories"][0]["title"], "文库");
    let library=s.execute(&json!({"op":"feed","kind":"category","key":"komga","channel":entry["categories"][0]["id"]})).unwrap();
    assert_eq!(library["comics"][0]["title"], "航线");
    let hits = s.execute(&search).unwrap();
    assert_eq!(hits["more"], true);
    let info = s
        .execute(&json!({"op":"detail","key":"komga","id":"007"}))
        .unwrap();
    assert_eq!(info["author"], "林舟");
    assert_eq!(
        info["chapters"],
        json!([{"id":"10","title":"start","group":""},{"id":"2","title":"end","group":""}])
    );
    let pages = s
        .execute(&json!({"op":"pages","key":"komga","id":"007","chapter":"10"}))
        .unwrap();
    assert!(!pages.to_string().contains("komga.invalid"));
    let image = |url: &Value| s.execute(&json!({"op":"image","key":"komga","url":url}));
    let cover = &info["book"]["cover"];
    assert_eq!(image(cover).unwrap(), image(&pages["images"][0]).unwrap());
    assert_eq!(image(&pages["images"][1]), Err("login_expired"));
    assert_eq!(image(cover), Err("stale"));
    assert_eq!(s.execute(&search), Err("login_required"));
}

#[test]
fn different_windows_and_covers_do_not_cancel_search_but_a_new_query_does() {
    let (ready, started) = mpsc::channel();
    let (release, wait) = mpsc::channel();
    let wait = Mutex::new(wait);
    let (_dir, s) = setup(move |req, _| {
        if req.uri().path() == "/old" {
            ready.send(()).unwrap();
            wait.lock()
                .unwrap()
                .recv_timeout(Duration::from_secs(10))
                .unwrap();
        }
        reply(
            r#"{"comics":[{"id":"007","title":"book","cover":"https://denied.invalid/cover.png"}]}"#,
        )
    });
    let script = r#"class Concurrent extends ComicSource {
        key="concurrent"; name="Concurrent"; version="1.0.0";
        search={load:async term => JSON.parse((await Network.get("https://allowed.invalid/" + term)).body)}
    }"#;
    let preview = s.execute(&json!({"op":"prepare","script":script})).unwrap();
    s.execute(
        &json!({"op":"commit","ticket":preview["ticket"],"origins":["https://allowed.invalid"]}),
    )
    .unwrap();
    let request = |q: &str, lane: &str| json!({"op":"feed","key":"concurrent","kind":"search","keyword":q,"lane":lane});
    let pending = s.clone();
    let first = thread::spawn(move || pending.execute(&request("old", "one")));
    started.recv_timeout(Duration::from_secs(10)).unwrap();
    let other = s.execute(&request("current", "two")).unwrap();
    let url = &other["comics"][0]["cover"];
    assert!(!url.as_str().unwrap().contains("denied"));
    assert_eq!(
        s.execute(&json!({"op":"image","key":"concurrent","url":url})),
        Err("invalid_origin")
    );
    assert!(s.execute(&request("replacement", "one")).is_ok());
    release.send(()).unwrap();
    assert_eq!(first.join().unwrap(), Err("cancelled"));

    // Home jobs may issue several requests per instance. Only the matching
    // lane should be discarded when a new batch supersedes a slow request.
    let digest = s.execute(&json!({"op":"state"})).unwrap()["items"][0]["scriptDigest"].clone();
    let daily = |tag: &str, lane: &str| {
        json!({"op":"homeDaily","origins":[{
        "key":"concurrent","scriptDigest":digest,"channel":"","logged":false
    }],"lane":lane,"day":0,"seed":0,"batch":0,"tags":[tag]})
    };
    let request = daily("old", "card");
    let pending = s.clone();
    let old = thread::spawn(move || pending.execute(&request));
    started.recv_timeout(Duration::from_secs(10)).unwrap();
    assert!(s.execute(&daily("other", "sibling")).is_ok());
    assert!(s.execute(&daily("new", "card")).is_ok());
    release.send(()).unwrap();
    assert_eq!(old.join().unwrap(), Err("cancelled"));
}

#[test]
fn browsing_applies_language_defaults_and_stops_repeated_cursors() {
    let (_dir, s) = setup(|_, _| Err("offline"));
    let script = r#"class Demo extends ComicSource {
        key="nhentai"; name="QA"; version="1.0.0";
        search={
            optionList:[{label:"Sort",options:["asc-A","desc-D"],default:"desc"}],
            loadNext:(q,opts,next)=>({comics:[{id:1,title:q+":"+opts.join()}],next:"same"})
        }
        category={parts:[{type:"dynamic",loader:()=>[
            {label:"Ocean",target:{page:"category",attributes:{category:"ocean",param:"42"}}},
            {label:"Old",target:"category:sky@27"},
            {label:"Archive",target:{action:"search",keyword:"air",options:["asc"]}},
            {label:"Find",target:"search:sea"}
        ]}]}
        categoryComics={optionLoader:(cat,param)=>[{label:cat,options:[param+"-Selected"]}],
            load:(cat,param,opts,page)=>({comics:[{id:2,title:cat+":"+opts[0]}],maxPage:1})}
        explore=[{type:"mixed",title:"Mix",load:()=>({data:[[{id:"1",title:"A"}],{comics:[{id:"1",title:"duplicate"},{id:"2",title:"B"}]}],maxPage:1})}]
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    let mut query =
        json!({"op":"feed","key":"nhentai","kind":"search","keyword":" wind ","language":"zh"});
    let first = s.execute(&query).unwrap();
    assert_eq!(first["comics"][0]["title"], "wind language:chinese:desc");
    query["page"] = json!(2);
    query["cursor"] = first["cursor"].clone();
    assert_eq!(s.execute(&query).unwrap()["more"], false);
    let mut menu = json!({"op":"browseInfo","key":"nhentai"});
    let info = s.execute(&menu).unwrap();
    menu["channel"] = info["categories"][0]["id"].clone();
    assert_eq!(
        s.execute(&menu).unwrap()["categoryFilters"][0]["value"],
        "42"
    );
    let books = s
        .execute(&json!({"op":"feed","kind":"category","key":"nhentai","channel":menu["channel"]}))
        .unwrap();
    assert_eq!(books["comics"][0]["title"], "ocean:42");
    for (index, expected) in [(1, "sky:27"), (2, "air:asc"), (3, "sea:desc")] {
        let books = s
            .execute(&json!({"op":"feed","kind":"category","key":"nhentai",
                "channel":info["categories"][index]["id"]}))
            .unwrap();
        assert_eq!(books["comics"][0]["title"], expected);
    }
    let mixed = s
        .execute(&json!({"op":"feed","kind":"discover","key":"nhentai","channel":"0"}))
        .unwrap();
    assert_eq!(mixed["comics"].as_array().unwrap().len(), 2);
}

#[test]
fn unavailable_dynamic_categories_do_not_block_search_or_discovery() {
    let (_dir, s) = setup(|_, _| Err("offline"));
    let script = r#"class Demo extends ComicSource {
        key="library"; name="Library"; version="1.0.0";
        search={load:()=>({comics:[],maxPage:1})}
        explore=[{title:"New",type:"multiPageComicList",load:()=>({comics:[],maxPage:1})}]
        category={parts:[{type:"dynamic",loader:()=>{ throw new Error("offline") }}]}
        categoryComics={load:()=>({comics:[],maxPage:1})}
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    for kind in ["search", "discover", "detail"] {
        let info = s
            .execute(&json!({"op":"browseInfo","key":"library","kind":kind}))
            .unwrap();
        assert_eq!(info["search"], true);
        assert_eq!(info["discover"][0]["title"], "New");
    }
    let digest = s.execute(&json!({"op":"state"})).unwrap()["items"][0]["scriptDigest"].clone();
    let daily = json!({"op":"homeDaily","tags":["example"],"day":1234,"seed":0,"batch":0,
        "origins":[{"key":"library","scriptDigest":digest,"logged":false}]});
    assert_eq!(s.execute(&daily).unwrap()["comics"], json!([]));
    let grid = json!({"op":"browseInfo","key":"library","kind":"category"});
    assert_eq!(s.execute(&grid), Err("source_error"));
    // Reading the filters of an already selected category must not fetch the list again.
    let mut menu = grid;
    menu["channel"] = json!(r#"["category","saved",null]"#);
    assert_eq!(s.execute(&menu).unwrap()["categoryFilters"], json!([]));
}

fn chapter_job(s: &SourceShelf) -> Value {
    let script = r#"class NetworkPages extends ComicSource {
        key="pages";name="Pages";version="1.0.0"
        comic={loadEp:()=>({images:["https://pages.invalid/one","https://pages.invalid/two"]})}
    }"#;
    let preview = s.execute(&json!({"op":"prepare","script":script})).unwrap();
    s.execute(
        &json!({"op":"commit","ticket":preview["ticket"],"origins":["https://pages.invalid"]}),
    )
    .unwrap();
    let state = s
        .execute(
            &json!({"op":"enqueue","book":{"key":"pages","id":"../series","title":"book"},
        "chapters":[{"id":"../chapter","group":"卷一","title":"start"}]}),
        )
        .unwrap();
    state["downloads"][0]["job"].clone()
}

fn png_response() -> Result<Response<Vec<u8>>> {
    use image::ImageEncoder;
    let mut data = vec![];
    image::codecs::png::PngEncoder::new(&mut data)
        .write_image(&[80; 64], 8, 8, image::ExtendedColorType::L8)
        .unwrap();
    Ok(Response::new(data))
}

#[test]
fn transient_read_retries_once_and_offline_failure_keeps_first_page() {
    use std::sync::atomic::{AtomicUsize, Ordering};
    let count = Arc::new(AtomicUsize::new(0));
    let calls = count.clone();
    let (dir, s) = setup(move |request, _| {
        let i = calls.fetch_add(1, Ordering::SeqCst);
        assert_eq!(request.uri().path(), if i < 2 { "/one" } else { "/two" });
        match i {
            0 => Err("timeout"),
            2 | 3 => Err("offline"),
            _ => png_response(),
        }
    });
    let id = chapter_job(&s);
    let step = json!({"op":"step","job":id});
    let first = s.execute(&step).unwrap();
    assert_eq!(first["downloads"][0]["done"], 1);
    let failed = s.execute(&step).unwrap();
    assert_eq!(failed["downloads"][0]["error"], "offline");
    assert_eq!(failed["downloads"][0]["status"], "failed");
    assert_eq!(failed["downloads"][0]["done"], 1);
    assert_eq!(count.load(Ordering::SeqCst), 4);
    s.execute(&json!({"op":"resume","job":id})).unwrap();
    assert_eq!(
        s.execute(&step).unwrap()["downloads"][0]["status"],
        "complete"
    );
    assert_eq!(count.load(Ordering::SeqCst), 5);
    let saved = std::fs::read_to_string(dir.path().join("personal/library.json")).unwrap();
    assert!(!saved.contains("https://"));
    assert!(!dir.path().join("chapter").exists());
}

#[test]
fn pause_removal_and_source_revocation_win_over_late_images() {
    for command in ["pause", "cancelDownload", "enable", "navigate"] {
        let (start, ready) = mpsc::sync_channel(1);
        let (release, wait) = mpsc::sync_channel(1);
        let wait = Mutex::new(wait);
        let (_dir, s) = setup(move |_, _| {
            start.send(()).unwrap();
            wait.lock()
                .unwrap()
                .recv_timeout(Duration::from_secs(10))
                .unwrap();
            png_response()
        });
        let id = chapter_job(&s);
        let in_flight = s.clone();
        let step = json!({"op":"step","job":id});
        let join = thread::spawn(move || in_flight.execute(&step));
        ready.recv_timeout(Duration::from_secs(10)).unwrap();
        if command == "navigate" {
            s.cancel(String::new());
        } else {
            s.execute(&json!({"op":command,"key":"pages","job":id,"value":false}))
                .unwrap();
        }
        release.send(()).unwrap();
        let value = join.join().unwrap().unwrap();
        let job = &value["downloads"][0];
        match command {
            "pause" => {
                assert_eq!(job["status"], "paused");
                assert_eq!(job["done"], 0);
            }
            "cancelDownload" => assert_eq!(value["downloads"], json!([])),
            "enable" => {
                assert_eq!(job["status"], "failed");
                assert_eq!(job["done"], 0);
            }
            _ => assert_eq!(job["done"], 1),
        }
    }
}

#[test]
fn never_replay_failed_writes() {
    use std::sync::atomic::{AtomicUsize, Ordering};
    let count = Arc::new(AtomicUsize::new(0));
    let calls = count.clone();
    let (_dir, s) = setup(move |req, _| {
        assert_eq!(req.method(), "POST");
        calls.fetch_add(1, Ordering::SeqCst);
        Err("timeout")
    });
    let script = r#"class Remote extends ComicSource{
        name="Remote";key="remote";version="1.0.0"
        favorites={loadComics:()=>({comics:[]}),addOrDelFavorite:async()=>Network.sendRequest("POST","https://write.invalid/",{},null)}
    }"#;
    let preview = s.execute(&json!({"op":"prepare","script":script})).unwrap();
    s.execute(
        &json!({"op":"commit","ticket":preview["ticket"],"origins":["https://write.invalid"]}),
    )
    .unwrap();
    assert!(s
        .execute(&json!({"op":"remoteFavorite","key":"remote","id":"1","enabled":true}))
        .is_err());
    assert_eq!(count.load(Ordering::SeqCst), 1);
}

#[test]
fn large_pages_are_decoded_individually_and_cache_is_bounded() {
    use image::{ExtendedColorType, ImageEncoder};
    let mut png = vec![];
    image::codecs::png::PngEncoder::new(&mut png)
        .write_image(
            &vec![120; 4096 * 4096 * 3],
            4096,
            4096,
            ExtendedColorType::Rgb8,
        )
        .unwrap();
    assert!(media::response(png).is_ok());
    let mut wide = vec![];
    image::codecs::png::PngEncoder::new(&mut wide)
        .write_image(&[0; 32769], 32769, 1, ExtendedColorType::L8)
        .unwrap();
    assert!(media::response(wide).is_err());
    let mut refs = media::References::default();
    let payload = json!({"bytes":"A".repeat(2<<20)});
    for i in 0..24 {
        let mut batch = media::Batch::default();
        let page = media::Page {
            chapter: "c".into(),
            group: None,
            index: i,
        };
        let ticket = batch
            .add("key", "book", Some(page), &i.to_string())
            .unwrap();
        refs.publish(batch, &Item::default());
        refs.cache(&ticket, &payload);
    }
    assert_eq!(refs.cache_bytes, 32 << 20);
    refs.revoke("key");
    assert_eq!(refs.cache_bytes, 0);
}

#[test]
fn webdav_never_overwrites_a_newer_copy_or_reuses_credentials_in_a_source() {
    use std::sync::atomic::{AtomicBool, Ordering};
    let first_read = AtomicBool::new(true);
    let remote = Mutex::new(Vec::new());
    let (_dir, s) = setup(move |req, _| {
        assert_eq!(req.uri().host(), Some("dav.invalid"));
        assert!(!req.headers().contains_key("cookie"));
        let mut body = remote.lock().unwrap();
        if req.method() == "GET" {
            if first_read.swap(false, Ordering::Relaxed) {
                assert!(!req.headers().contains_key("authorization"));
            } else {
                assert_eq!(req.headers()["authorization"], "Basic cmVhZGVyOnBhc3M=");
            }
        } else {
            assert_eq!(req.method(), "PUT");
            assert_eq!(req.headers()["authorization"], "Basic cmVhZGVyOnBhc3M=");
            if body.is_empty() {
                assert_eq!(req.headers()["if-none-match"], "*");
            } else if req.headers().get("if-match").and_then(|v| v.to_str().ok()) != Some("\"v1\"")
            {
                return Ok(Response::builder().status(412).body(vec![]).unwrap());
            }
            *body = req.body().clone();
        }
        Ok(Response::builder()
            .header("etag", "\"v1\"")
            .body(body.clone())
            .unwrap())
    });
    let url = "https://dav.invalid/files/library.json";
    let exported = s.execute(&json!({"op":"backupExport","host":{}})).unwrap();
    let mut push = json!({"op":"syncPush","url":url,"content":exported["content"],"username":"reader","password":"pass"});
    let created = s.execute(&push).unwrap();
    assert_eq!(s.execute(&push), Err("conflict"));
    let read = s.execute(&json!({"op":"syncPull","url":url})).unwrap();
    assert_eq!(read["content"], exported["content"]);
    assert_eq!(read["etag"], created["etag"]);
    push["etag"] = json!("*");
    assert_eq!(s.execute(&push), Err("conflict"));
    push["etag"] = read["etag"].clone();
    assert_eq!(s.execute(&push), Err("conflict")); // no confirmed import yet
    let read = s
        .execute(&json!({"op":"syncPull","url":url,"username":"reader","password":"pass"}))
        .unwrap();
    let inspected = s
        .execute(&json!({"op":"backupInspect","content":read["content"]}))
        .unwrap();
    s.execute(
        &json!({"op":"backupApply","content":read["content"],"revision":inspected["revision"]}),
    )
    .unwrap();
    s.execute(&push).unwrap();
    for bad in [
        "http://dav.invalid/file",
        "https://a:b@dav.invalid/file",
        "https://dav.invalid/file?token=1",
    ] {
        push["url"] = json!(bad);
        assert_eq!(s.execute(&push), Err("invalid_origin"));
    }
}
