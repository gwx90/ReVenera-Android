//! The shared shelf owns scripts, network policy, account data and grants.
//! Keep one key per data directory. Only its nonsecret ID lives on disk.
use crate::ID;
use revenera_core::SourceShelf;
use serde::{de::DeserializeOwned, Deserialize};
use serde_json::Value;
use std::{
    fs::{self, File},
    io::{Read, Write},
    path::Path,
    process::{Command, Stdio},
    sync::Arc,
};

#[derive(Deserialize)]
pub struct State {
    pub external: bool,
    pub persistent: bool,
    pub selected: String,
    pub items: Vec<Source>,
}

#[derive(Clone, Deserialize, Default)]
pub struct Source {
    pub key: String,
    pub name: String,
    pub version: String,
    pub url: String,
    #[serde(rename = "scriptDigest")]
    pub script_digest: String,
    #[serde(default, rename = "sessionId")]
    pub session_id: String,
    pub enabled: bool,
    pub granted: bool,
    pub logged: bool,
    pub login: bool,
    pub cookies: Vec<String>,
    pub website: String,
    pub register: String,
    pub ranking: Vec<String>,
    #[serde(skip)]
    pub rank_labels: Vec<crate::browse::Choice>,
    pub search: bool,
    #[serde(default)]
    pub direct: bool,
    #[serde(default, rename = "tagSuggestions")]
    pub tag_suggestions: bool,
    pub builtin: String,
    pub origins: Vec<String>,
}

fn period(value: &str) -> (&str, &str) {
    value.split_once('-').unwrap_or((value, value))
}

impl Source {
    /// Only hold a non-secret revision in GTK. The shelf owns credentials
    /// and rejects a delayed operation after an account or settings change.
    pub fn scoped(&self, mut input: Value) -> Value {
        input["key"] = Value::from(self.key.as_str());
        input["scriptDigest"] = Value::from(self.script_digest.as_str());
        if !self.session_id.is_empty() {
            input["sessionId"] = Value::from(self.session_id.as_str());
        }
        input
    }

    pub fn periods(&self) -> impl Iterator<Item = (&str, &str)> {
        self.ranking.iter().map(|value| {
            let (id, raw) = period(value);
            let label = self.rank_labels.iter().find(|choice| choice.id == id);
            (id, label.map_or(raw, |choice| choice.title.as_str()))
        })
    }
}

#[test]
fn display_name_does_not_replace_period_key() {
    assert_eq!(period("month-本月-热门"), ("month", "本月-热门"));
    assert_eq!(period("day"), ("day", "day"));
    let source = Source {
        ranking: vec!["day-日榜".into(), "month-月榜".into()],
        rank_labels: vec![crate::browse::Choice {
            id: "day".into(),
            title: "Daily".into(),
        }],
        ..Source::default()
    };
    assert_eq!(
        source.periods().collect::<Vec<_>>(),
        [("day", "Daily"), ("month", "月榜")]
    );
}

#[derive(Clone, Deserialize)]
pub struct Listing {
    pub name: String,
    pub key: String,
    pub version: String,
    pub url: String,
}

#[derive(Deserialize)]
pub struct Preview {
    pub ticket: String,
    pub key: String,
    pub name: String,
    pub version: String,
    pub origins: Vec<String>,
    pub update: bool,
}

#[derive(Deserialize)]
pub struct Comic {
    pub title: String,
}

pub fn perform<T: DeserializeOwned>(shelf: &SourceShelf, mut request: Value) -> Result<T, String> {
    if let Some(input) = request.as_object_mut() {
        input
            .entry("uiLanguage")
            .or_insert_with(|| Value::from(crate::i18n::source_language()));
    }
    let mut reply: Value =
        serde_json::from_str(&shelf.perform(request.to_string())).map_err(|_| "source_error")?;
    if reply["ok"] != true {
        return Err(reply["error"]
            .as_str()
            .unwrap_or("source_error")
            .to_string());
    }
    serde_json::from_value(reply["data"].take()).map_err(|_| "source_error".into())
}

pub fn open(directory: &Path) -> Option<Arc<SourceShelf>> {
    let key = vault_key(&directory.join("SourceKey.id")).unwrap_or_default();
    open_with_key(directory, key)
}

fn open_with_key(directory: &Path, key: Vec<u8>) -> Option<Arc<SourceShelf>> {
    let external = !cfg!(feature = "restricted-sources");
    SourceShelf::new(directory.join("Sources").to_str()?.into(), external, key).ok()
}

fn random_hex(bytes: usize) -> Option<String> {
    let mut data = vec![0; bytes];
    File::open("/dev/urandom")
        .ok()?
        .read_exact(&mut data)
        .ok()?;
    Some(data.iter().map(|b| format!("{b:02x}")).collect())
}

fn decode_key(text: &[u8]) -> Option<Vec<u8>> {
    let text = std::str::from_utf8(text).ok()?.trim_end();
    if text.len() != 64 || !text.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    (0..64)
        .step_by(2)
        .map(|i| u8::from_str_radix(&text[i..i + 2], 16).ok())
        .collect()
}

fn vault_key(marker: &Path) -> Option<Vec<u8>> {
    // Never replace a locked, unavailable or malformed Secret Service item.
    let mut cmd = Command::new("/usr/bin/secret-tool");
    cmd.stderr(Stdio::null());
    if marker.try_exists().ok()? {
        let id = fs::read_to_string(marker).ok()?;
        if id.len() != 32 || !id.bytes().all(|b| b.is_ascii_hexdigit()) {
            return None;
        }
        let out = cmd
            .args(["lookup", "application", ID, "profile", &id])
            .output()
            .ok()?;
        return out
            .status
            .success()
            .then(|| decode_key(&out.stdout))
            .flatten();
    }
    let id = random_hex(16)?;
    let key = random_hex(32)?;
    let mut child = cmd
        .args([
            "store",
            "--label=ReVenera 漫画源",
            "application",
            ID,
            "profile",
            &id,
        ])
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .spawn()
        .ok()?;
    let sent = child.stdin.take()?.write_all(key.as_bytes());
    if !child.wait().ok()?.success() || sent.is_err() {
        return None;
    }
    File::create_new(marker)
        .ok()?
        .write_all(id.as_bytes())
        .ok()?;
    decode_key(key.as_bytes())
}

pub fn read_script(path: &Path) -> Result<String, String> {
    const SIZE: u64 = 4 * 1024 * 1024;
    if !path.is_file() {
        return Err("file".into());
    }
    let mut script = String::new();
    File::open(path)
        .and_then(|file| file.take(SIZE + 1).read_to_string(&mut script))
        .map_err(|_| "file")?;
    if script.len() > SIZE as usize {
        return Err("limit".into());
    }
    Ok(script)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn channel_enforces_catalog_and_install_policy_in_the_shelf() {
        use serde_json::json;
        let dir = tempfile::tempdir().unwrap();
        let shelf = open_with_key(dir.path(), Vec::new()).unwrap();
        let state: State = perform(&shelf, json!({"op":"state"})).unwrap();
        let catalog = perform::<Vec<Listing>>(&shelf, json!({"op":"catalog","url":"official"}));
        let script = perform::<Preview>(
            &shelf,
            json!({
                "op":"prepare", "script":include_str!("../../protocol/source/v1/source.js")
            }),
        );
        if cfg!(feature = "restricted-sources") {
            assert!(!state.external);
            assert!(matches!(catalog, Err(code) if code == "denied"));
            assert!(matches!(script, Err(code) if code == "denied"));
        } else {
            assert!(state.external);
            assert!(!catalog.unwrap().is_empty());
            assert_eq!(script.unwrap().key, "b2_local");
        }
        let builtin: Preview = perform(&shelf, json!({"op":"prepare","builtin":"xkcd"})).unwrap();
        let installed: State =
            perform(&shelf, json!({"op":"commit","ticket":builtin.ticket})).unwrap();
        assert_eq!(installed.items[0].builtin, "xkcd");
    }

    #[test]
    fn website_callback_stays_with_the_original_script_and_origin() {
        use serde_json::json;
        let dir = tempfile::tempdir().unwrap();
        let shelf = SourceShelf::new(dir.path().to_str().unwrap().into(), true, vec![]).unwrap();
        let script = include_str!("../../protocol/source/v1/web.js");
        let install = |code: &str| {
            let preview: Preview = perform(&shelf, json!({"op":"prepare","script":code})).unwrap();
            let installed: State = perform(
                &shelf,
                json!({"op":"commit","ticket":preview.ticket,
                "origins":["https://login.example.invalid","https://other.example.invalid"]}),
            )
            .unwrap();
            installed.items.into_iter().next().unwrap()
        };
        let source = install(script);
        let request = |op: Value| perform::<Value>(&shelf, op);
        let logged = || request(json!({"op":"state"})).unwrap()["items"][0]["logged"] == true;
        let mut callback = json!({"op":"web","key":source.key,"scriptDigest":source.script_digest,
            "url":"https://other.example.invalid/done","title":"Done","cookies":"session=fixture",
            "storage":{"token":"accepted"}});
        assert_eq!(request(callback.clone()).unwrap_err(), "invalid_origin");
        callback["url"] = json!("https://login.example.invalid/done");
        request(callback.clone()).unwrap();
        assert!(logged());
        request(json!({"op":"grant","key":source.key,"value":true})).unwrap();
        assert_eq!(
            request(json!({"op":"rank","key":source.key,"period":"day"})).unwrap_err(),
            "login_expired"
        );
        assert!(!logged());
        request(json!({"op":"cookies","key":source.key,"values":["accepted"]})).unwrap();
        assert!(logged());
        let edited = install(&format!("{script}\n// edited"));
        assert_eq!(request(callback.clone()).unwrap_err(), "stale");
        assert!(!logged());
        callback["scriptDigest"] = json!(edited.script_digest);
        request(callback).unwrap();
        assert!(logged());
    }

    #[test]
    fn validate_vault_material_before_use() {
        let key = random_hex(32).unwrap();
        assert_eq!(decode_key(format!("{key}\n").as_bytes()).unwrap().len(), 32);
        assert_ne!(random_hex(32).unwrap(), key);
        for invalid in [key[..62].to_string(), "g".repeat(64), "🌍".repeat(16)] {
            assert!(decode_key(invalid.as_bytes()).is_none());
        }
    }

    #[test]
    fn bounded_local_import() {
        let file = tempfile::NamedTempFile::new().unwrap();
        fs::write(file.path(), [255]).unwrap();
        assert_eq!(read_script(file.path()).unwrap_err(), "file");
        fs::write(file.path(), vec![b' '; 4 * 1024 * 1024 + 1]).unwrap();
        assert_eq!(read_script(file.path()).unwrap_err(), "limit");
    }
}
