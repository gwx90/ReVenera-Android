use super::{Item, Registry, Result, Session, LIMIT};
use base64::{engine::general_purpose::STANDARD, Engine};
use ring::{
    aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM},
    digest,
    rand::{SecureRandom, SystemRandom},
};
use std::{
    fs::{self, OpenOptions},
    io::{ErrorKind, Read, Write},
    path::PathBuf,
};

fn random<const N: usize>() -> Result<[u8; N]> {
    let mut bytes = [0; N];
    SystemRandom::new()
        .fill(&mut bytes)
        .map_err(|_| "storage")?;
    Ok(bytes)
}
pub(super) fn ticket() -> Result<String> {
    Ok(base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(random::<18>()?))
}

// Bind each encrypted session to the exact code, permissions and account endpoint.
// Changing any of them requires a fresh login.
fn context(item: &Item) -> Aad<Vec<u8>> {
    let digest = digest::digest(&digest::SHA256, item.script.as_bytes());
    Aad::from(
        serde_json::to_vec(&(
            "revenera-shelf/1",
            &item.key,
            &item.version,
            &item.builtin,
            &item.server,
            &item.origins,
            digest.as_ref(),
        ))
        .unwrap(),
    )
}

/// The host stores the entire versioned registry. Credentials have already
/// been sealed by the core. A failed replace must leave the previous bytes
/// readable. Returning None is only valid for a missing registry.
pub trait SourceRegistryStore: Send + Sync {
    fn read(&self, maximum: usize) -> std::io::Result<Option<Vec<u8>>>;
    fn replace(&self, bytes: &[u8]) -> std::io::Result<()>;
}

pub(super) struct FileStore(pub PathBuf);

impl SourceRegistryStore for FileStore {
    fn read(&self, maximum: usize) -> std::io::Result<Option<Vec<u8>>> {
        let file = match fs::File::open(&self.0) {
            Ok(f) => f,
            Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
            Err(e) => return Err(e),
        };
        let mut bytes = Vec::new();
        file.take(maximum as u64 + 1).read_to_end(&mut bytes)?;
        Ok(Some(bytes))
    }
    fn replace(&self, bytes: &[u8]) -> std::io::Result<()> {
        atomic(&self.0, bytes).map_err(std::io::Error::other)
    }
}

pub(super) struct Vault {
    store: std::sync::Arc<dyn SourceRegistryStore>,
    key: Option<LessSafeKey>,
}

impl Vault {
    pub fn open(store: std::sync::Arc<dyn SourceRegistryStore>, key: Vec<u8>) -> Result<Self> {
        let key = if key.is_empty() {
            None
        } else {
            Some(LessSafeKey::new(
                UnboundKey::new(&AES_256_GCM, &key).map_err(|_| "storage")?,
            ))
        };
        Ok(Self { store, key })
    }
    pub fn persistent(&self) -> bool {
        self.key.is_some()
    }
    pub fn read(&self) -> Result<Registry> {
        let Some(bytes) = self.store.read(LIMIT).map_err(|_| "storage")? else {
            return Ok(Registry {
                version: 1,
                items: vec![],
                selected: String::new(),
            });
        };
        if bytes.len() > LIMIT {
            return Err("limit");
        }
        let mut r: Registry = serde_json::from_slice(&bytes).map_err(|_| "storage")?;
        if r.version != 1 || r.items.len() > 128 {
            return Err("storage");
        }
        for item in &mut r.items {
            item.session = self.decrypt(item).unwrap_or_default();
            item.session_id = ticket()?;
        }
        Ok(r)
    }
    fn decrypt(&self, item: &Item) -> Option<Session> {
        let key = self.key.as_ref()?;
        let mut bytes = STANDARD.decode(&item.sealed).ok()?;
        let (nonce, data) = bytes.split_at_mut_checked(12)?;
        let data = key
            .open_in_place(
                Nonce::try_assume_unique_for_key(nonce).ok()?,
                context(item),
                data,
            )
            .ok()?;
        serde_json::from_slice(data).ok()
    }
    pub fn seal(&self, item: &mut Item) -> Result<()> {
        item.sealed.clear();
        if let Some(key) = &self.key {
            let mut data = serde_json::to_vec(&item.session).map_err(|_| "storage")?;
            if data.len() > super::MAX_SCRIPT {
                return Err("limit");
            }
            let nonce = random::<12>()?;
            key.seal_in_place_append_tag(
                Nonce::assume_unique_for_key(nonce),
                context(item),
                &mut data,
            )
            .map_err(|_| "storage")?;
            item.sealed = STANDARD.encode([nonce.as_slice(), data.as_slice()].concat());
        }
        Ok(())
    }
    pub fn write(&self, registry: &Registry) -> Result<()> {
        let bytes = serde_json::to_vec(registry).map_err(|_| "storage")?;
        if bytes.len() > LIMIT {
            return Err("limit");
        }
        self.store.replace(&bytes).map_err(|_| "storage")
    }
}

pub(super) fn atomic(path: &std::path::Path, bytes: &[u8]) -> Result<()> {
    let tmp = path.with_extension(ticket()?);
    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    let mut file = opts.open(&tmp).map_err(|_| "storage")?;
    let result = file.write_all(bytes).and_then(|_| file.sync_all());
    drop(file);
    if result.and_then(|_| fs::rename(&tmp, path)).is_err() {
        let _ = fs::remove_file(&tmp);
        return Err("storage");
    }
    Ok(())
}
