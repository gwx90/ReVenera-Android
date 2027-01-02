#![cfg(feature = "shelf")]
use revenera_core::{
    SourceCancellation, SourceHttpRequest, SourceHttpResponse, SourceNetwork, SourceRegistryStore,
    SourceShelf,
};
use serde_json::{json, Value};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};

#[derive(Default)]
struct Store {
    bytes: Mutex<Option<Vec<u8>>>,
    refuse: AtomicBool,
}
impl SourceRegistryStore for Store {
    fn read(&self, _: usize) -> std::io::Result<Option<Vec<u8>>> {
        Ok(self.bytes.lock().unwrap().clone())
    }
    fn replace(&self, bytes: &[u8]) -> std::io::Result<()> {
        if self.refuse.load(Ordering::SeqCst) {
            return Err(std::io::Error::other("no space"));
        }
        *self.bytes.lock().unwrap() = Some(bytes.to_vec());
        Ok(())
    }
}

struct Offline;
impl SourceNetwork for Offline {
    fn send(
        &self,
        _: SourceHttpRequest<Vec<u8>>,
        _: &SourceCancellation,
    ) -> Result<SourceHttpResponse<Vec<u8>>, &'static str> {
        panic!("this fixture does not use the network")
    }
}

#[test]
fn registry_has_one_writer_and_does_not_publish_a_failed_session() {
    let dir = tempfile::tempdir().unwrap();
    let store = Arc::new(Store::default());
    let open = || {
        SourceShelf::with_adapters(
            dir.path().into(),
            true,
            vec![42; 32],
            store.clone(),
            Arc::new(Offline),
        )
        .unwrap()
    };
    let call = |s: &SourceShelf, v: Value| {
        serde_json::from_str::<Value>(&s.perform(v.to_string())).unwrap()
    };
    let s = open();
    let script = include_str!("../../protocol/source/v1/web.js");
    let preview = call(&s, json!({"op":"prepare","script":script}));
    assert_eq!(
        call(
            &s,
            json!({"op":"commit","ticket":preview["data"]["ticket"]})
        )["ok"],
        true
    );
    let login = json!({"op":"web","key":"sample","url":"https://login.example.invalid/done","title":"Done",
        "storage":{"token":"accepted","extra":"only-in-vault"}});
    let logged =
        |s: &SourceShelf| call(s, json!({"op":"state"}))["data"]["items"][0]["logged"].clone();
    store.refuse.store(true, Ordering::SeqCst);
    assert_eq!(call(&s, login.clone())["error"], "storage");
    assert_eq!(logged(&s), false);
    assert_eq!(logged(&open()), false);
    store.refuse.store(false, Ordering::SeqCst);
    assert_eq!(call(&s, login)["ok"], true);
    assert_eq!(logged(&open()), true);
    assert!(!dir.path().join("registry.json").exists());
    let bytes = store.read(0).unwrap().unwrap();
    assert!(!String::from_utf8(bytes).unwrap().contains("only-in-vault"));
}
