//! A single remote review belongs to this open profile. Pulling another
//! document, canceling sync or attempting a PUT consumes the prior review.
use super::*;
use crate::backup::Archive;
use std::collections::HashSet;
use std::sync::OnceLock;

enum State {
    Pulled([u8; 32]),
    Applying(Arc<OnceLock<Vec<u8>>>),
}

pub(super) struct Review {
    destination: String,
    etag: String,
    state: State,
}

fn target(req: &Value) -> String {
    crate::reader::pair(text(req, "url"), text(req, "username"))
}

fn digest(content: &str) -> [u8; 32] {
    use sha2::{Digest, Sha256};
    Sha256::digest(content).into()
}

impl Review {
    pub(super) fn new(req: &Value, content: &str, etag: &str) -> Self {
        Self {
            destination: target(req),
            etag: etag.into(),
            state: State::Pulled(digest(content)),
        }
    }

    pub(super) fn check(self, req: &Value, data: &Archive) -> Result<()> {
        let State::Applying(committed) = self.state else {
            return Err("conflict");
        };
        let inventory = Arc::try_unwrap(committed)
            .ok()
            .and_then(OnceLock::into_inner)
            .ok_or("conflict")?;
        if self.destination != target(req)
            || self.etag != text(req, "etag")
            || !crate::sync::covers(&inventory, data, exclusions(req))
        {
            return Err("conflict");
        }
        Ok(())
    }
}

fn exclusions(req: &Value) -> Vec<String> {
    req["exclude"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
        .map(str::to_owned)
        .collect()
}

// A concurrent pull or cancellation drops the only live reference in the
// shelf. Completing an earlier merge cannot restore a newer session's grant.
pub(super) struct Approval {
    slot: Arc<OnceLock<Vec<u8>>>,
    inventory: Vec<u8>,
}

impl Approval {
    pub(super) fn commit(self) {
        let _ = self.slot.set(self.inventory);
    }
}

impl SourceShelf {
    pub(super) fn prepare_sync(&self, req: &Value, data: &Archive) -> Result<Option<Approval>> {
        let content = text(req, "content");
        let document = digest(content);
        let slot = {
            let mut inner = self.inner.lock().map_err(|_| "storage")?;
            let Some(review) = inner.review.as_mut() else {
                return Ok(None);
            };
            if data.omits_data()
                || !matches!(review.state, State::Pulled(original) if original == document)
            {
                inner.review = None;
                return Ok(None);
            }
            let slot = Arc::new(OnceLock::new());
            review.state = State::Applying(slot.clone());
            slot
        };
        let mut destinations = HashSet::new();
        let mut copies = HashMap::new();
        if let Some(map) = req["localMap"].as_object() {
            for (source, name) in map {
                let name = name.as_str().ok_or("invalid_arguments")?;
                if !destinations.insert(name) {
                    return Ok(None);
                }
                copies.insert(source.clone(), name.to_owned());
            }
        }
        let inventory = crate::sync::inventory(data, &copies, exclusions(req)).ok_or("conflict")?;
        Ok(Some(Approval { slot, inventory }))
    }
}
