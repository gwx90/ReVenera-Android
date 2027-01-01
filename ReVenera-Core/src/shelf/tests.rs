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
    let mut s = SourceShelf::new(dir.path().display().to_string(), true, vec![42; 32]).unwrap();
    Arc::get_mut(&mut s).unwrap().backend = Arc::new(TestBackend(f));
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
