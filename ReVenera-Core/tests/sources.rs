#![cfg(feature = "sources")]

use revenera_core::{SourceCancellation, SourceError, SourceSession, SourceTransport};
use serde_json::{json, Value};
use std::sync::Arc;
use std::time::Duration;

const SCRIPT: &str = include_str!("../../protocol/source/v1/source.js");
const SECOND: &str = include_str!("../../protocol/source/v1/second.js");
const CASES: &str = include_str!("../../protocol/source/v1/cases.json");

fn call(host: &SourceSession, op: &str, args: Value) -> Result<Value, SourceError> {
    host.call(op.to_string(), args.to_string(), SourceCancellation::new())
        .map(|v| serde_json::from_str(&v).unwrap())
}

#[test]
fn replay_android_vectors_in_one_real_vm() {
    let suite: Value = serde_json::from_str(CASES).unwrap();
    assert_eq!(suite["version"], 1);
    let key = suite["source"].as_str().unwrap();
    let vm = SourceSession::new(key.into(), SCRIPT.into(), None).unwrap();
    let metadata: Value = serde_json::from_str(&vm.metadata()).unwrap();
    assert_eq!(metadata["key"], key);
    assert_eq!(metadata["ranking"], json!(["day-日榜", "month-月榜"]));
    let cases = suite["cases"].as_array().unwrap();
    assert!(!cases.is_empty());
    for row in cases {
        let cancel = SourceCancellation::new();
        let timer = (row["error"] == "cancelled").then(|| {
            let token = cancel.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(60));
                token.cancel();
            })
        });
        let answer = vm.call(
            row["operation"].as_str().unwrap().into(),
            row["args"].to_string(),
            cancel,
        );
        if let Some(timer) = timer {
            timer.join().unwrap()
        }
        match answer {
            Ok(body) => {
                assert!(
                    row.get("result").is_some(),
                    "unexpected success: {}",
                    row["name"]
                );
                assert_eq!(
                    serde_json::from_str::<Value>(&body).unwrap(),
                    row["result"],
                    "{}",
                    row["name"]
                );
            }
            Err(error) => assert_eq!(error.to_string(), row["error"], "{}", row["name"]),
        }
    }
    println!("QuickJS-NG: {} Android source vectors OK", cases.len());
}

#[test]
fn identical_ids_and_account_state_do_not_cross_sessions() {
    let a = SourceSession::new("b2_local".into(), SCRIPT.into(), None).unwrap();
    let b = SourceSession::new("b2_other".into(), SECOND.into(), None).unwrap();
    let results = [&a, &b].map(|vm| call(vm, "search.load", json!(["风", [], 1])).unwrap());
    assert_eq!(results[0]["comics"][0]["id"], "007");
    assert_eq!(results[1]["comics"][0]["id"], "007");
    assert_ne!(
        results[0]["comics"][0]["title"],
        results[1]["comics"][0]["title"]
    );
    assert_eq!(
        call(&a, "account.login", json!(["fixture", "accept"])).unwrap(),
        true
    );
    assert_eq!(call(&b, "isLogged", json!([])).unwrap(), false);
    assert_eq!(
        call(&b, "comic.loadInfo", json!(["007"])),
        Err(SourceError::Unsupported)
    );
    assert_eq!(call(&a, "isLogged", json!([])).unwrap(), true);
    assert!(SourceSession::new("wrong".into(), SCRIPT.into(), None).is_err());
}

const TRANSPORT_SCRIPT: &str = r#"
class Shelf extends ComicSource {
    key = 'shelf'
    name = '书架'
    version = '1.2.0'
    settings = {theme: {default: "blue"}}
    comic = {
        loadInfo: async id => {
            const url = 'https://shelf.invalid/books'
            if (id === 'other') return sendMessage({method:'load_data',key:'b2_local',data_key:'account'})
            if (id === 'ui') return sendMessage({method:'clipboard'})
            if (id === 'loop') { while (true) {} }
            if (id === 'secret') throw new Error('sensitive test string')
            await Network.setCookies(url, [{name:'test', value:'local'}])
            const cookies = await Network.getCookies(url)
            const result = await Network.get(url, {'Accept':'application/json'})
            return {id, title:result.body, cookies, theme:this.loadSetting('theme')}
        }
    }
}"#;

#[derive(Default)]
struct Transport(std::sync::Mutex<Vec<String>>);

impl SourceTransport for Transport {
    fn exchange(&self, key: String, message: String, token: Arc<SourceCancellation>) -> String {
        assert_eq!(key, "shelf");
        assert!(!token.is_cancelled());
        let request: Value = serde_json::from_str(&message).unwrap();
        assert_eq!(request["url"], "https://shelf.invalid/books");
        let op = request["function"].as_str().unwrap_or("http");
        self.0.lock().unwrap().push(op.to_owned());
        match op {
            "set" => "null".into(),
            "get" => json!([{"name":"test","value":"local"}]).to_string(),
            _ => {
                assert_eq!(request["http_method"], "GET");
                json!({"status":200,"body":"远行","headers":{}}).to_string()
            }
        }
    }
}

#[test]
fn delegates_only_source_scoped_transport_and_keeps_input_as_data() {
    let host = Arc::new(Transport::default());
    let vm =
        SourceSession::new("shelf".into(), TRANSPORT_SCRIPT.into(), Some(host.clone())).unwrap();
    for denied in ["ui", "other"] {
        assert_eq!(
            call(&vm, "comic.loadInfo", json!([denied])),
            Err(SourceError::Unsupported)
        );
    }
    let id = "02/风\"), this.saveData('account',true)//\n\0";
    let reply = call(&vm, "comic.loadInfo", json!([id])).unwrap();
    assert_eq!(
        reply,
        json!({"id":id,"title":"远行","cookies":[{"name":"test","value":"local"}],"theme":"blue"})
    );
    assert_eq!(*host.0.lock().unwrap(), ["set", "get", "http"]);
    assert_eq!(call(&vm, "isLogged", json!([])).unwrap(), false);
    assert_eq!(
        call(&vm, "comic.loadInfo", json!(["secret"])),
        Err(SourceError::SourceError)
    );
    let offline = SourceSession::new("shelf".into(), TRANSPORT_SCRIPT.into(), None).unwrap();
    assert_eq!(
        call(&offline, "comic.loadInfo", json!(["007"])),
        Err(SourceError::Offline)
    );
}

#[test]
fn interrupt_running_javascript_and_reject_cancelled_requests() {
    let vm = SourceSession::new("shelf".into(), TRANSPORT_SCRIPT.into(), None).unwrap();
    let cancel = SourceCancellation::new();
    let token = cancel.clone();
    let timer = std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(50));
        token.cancel()
    });
    let result = vm.call(
        "comic.loadInfo".into(),
        r#"["loop"]"#.into(),
        cancel.clone(),
    );
    timer.join().unwrap();
    assert_eq!(result, Err(SourceError::Cancelled));
    assert_eq!(
        vm.call("isLogged".into(), "[]".into(), cancel),
        Err(SourceError::Cancelled)
    );
    assert_eq!(call(&vm, "isLogged", json!([])).unwrap(), false);
}

#[test]
fn verify_header_and_retry_an_expired_session_at_most_once() {
    let script = r#"
    class Accounts extends ComicSource {
        key = "account"
        name = "本地"
        version = "1.0.0"
        logins = 0
        account = {
            login: () => ++this.logins > 0,
            logout: () => {throw new Error("remote unavailable")}
        }
        comic = {loadInfo: id => {
            if (id === "count") return this.logins
            if (id === "expired" || this.logins < 2) throw new Error("Login expired")
            return id
        }}
    }"#;
    for invalid in [
        "unrecognized",
        "class T extends ComicSource {}",
        &script.replace("logins = 0", "minAppVersion='9.0.0'"),
    ] {
        assert!(matches!(
            SourceSession::new("account".into(), invalid.into(), None),
            Err(SourceError::InvalidSource)
        ));
    }
    let vm = SourceSession::new("account".into(), script.into(), None).unwrap();
    call(&vm, "account.login", json!(["reader", "fixture"])).unwrap();
    assert_eq!(call(&vm, "comic.loadInfo", json!(["001"])).unwrap(), "001");
    assert_eq!(
        call(&vm, "comic.loadInfo", json!(["expired"])),
        Err(SourceError::LoginRequired)
    );
    assert_eq!(call(&vm, "comic.loadInfo", json!(["count"])).unwrap(), 3);
    call(&vm, "account.logout", json!([])).unwrap();
    assert_eq!(call(&vm, "isLogged", json!([])).unwrap(), false);
}

#[test]
fn overlapping_calls_are_busy_and_host_io_can_be_cancelled() {
    struct Gate(std::sync::mpsc::SyncSender<()>);

    impl SourceTransport for Gate {
        fn exchange(&self, _: String, _: String, token: Arc<SourceCancellation>) -> String {
            self.0.send(()).unwrap();
            // Bound this wait even if cancellation regresses.
            for _ in 0..500 {
                if token.is_cancelled() {
                    return String::new();
                }
                std::thread::sleep(Duration::from_millis(2));
            }
            panic!("transport did not receive cancellation");
        }
    }

    let (entered, waiting) = std::sync::mpsc::sync_channel(1);
    let vm = SourceSession::new(
        "shelf".into(),
        TRANSPORT_SCRIPT.into(),
        Some(Arc::new(Gate(entered))),
    )
    .unwrap();
    let token = SourceCancellation::new();
    let worker = {
        let vm = vm.clone();
        let cancel = token.clone();
        std::thread::spawn(move || vm.call("comic.loadInfo".into(), r#"["007"]"#.into(), cancel))
    };
    waiting.recv_timeout(Duration::from_secs(3)).unwrap();
    let concurrent = call(&vm, "isLogged", json!([]));
    token.cancel();
    assert_eq!(worker.join().unwrap(), Err(SourceError::Cancelled));
    assert_eq!(concurrent, Err(SourceError::Busy));
    assert_eq!(call(&vm, "isLogged", json!([])).unwrap(), false);
}
