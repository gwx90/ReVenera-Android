//! Signed RVP v1. No extraction or execution. The trusted host supplies its
//! channel policy, never the package. This module does not read or update pins.
use crate::home::provider_policy;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::{cmp::Ordering, collections::HashSet};
mod archive;

#[cfg_attr(feature = "ffi", derive(uniffi::Error))]
#[derive(thiserror::Error, Debug, PartialEq, Eq)]
pub enum RvpError {
    #[error("external packages disabled")]
    Channel,
    #[error("oversize package")]
    Size,
    #[error("invalid package")]
    Format,
    #[error("invalid publisher key")]
    Key,
    #[error("invalid signature")]
    Signature,
    #[error("incompatible host")]
    Host,
    #[error("invalid identifiers")]
    Identity,
    #[error("invalid version")]
    Version,
    #[error("missing required capability")]
    Capability,
    #[error("invalid provider or action")]
    Provider,
    #[error("no compatible component")]
    Component,
    #[error("different publisher")]
    Publisher,
    #[error("version or digest conflict")]
    Downgrade,
}
type Checked<T> = Result<T, RvpError>;

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct RvpHost {
    pub external_allowed: bool,
    pub capabilities: Vec<String>,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct RvpProvider {
    pub provider_id: String,
    pub capability: String,
    #[serde(default)]
    pub actions: Vec<String>,
}
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct RvpComponent {
    pub component_id: String,
    pub capability: String,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct RvpManifest {
    pub manifest_version: i32,
    pub plugin_id: String,
    pub plugin_version: String,
    pub host_api_version: i32,
    pub required_capabilities: Vec<String>,
    #[serde(default)]
    pub optional_capabilities: Vec<String>,
    pub providers: Vec<RvpProvider>,
    pub components: Vec<RvpComponent>,
}
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct RvpPackage {
    pub manifest: RvpManifest,
    pub fingerprint: String,
    pub digest: String,
}
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct RvpPin {
    pub version: String,
    pub fingerprint: String,
    pub digest: String,
    pub installed: bool,
}

fn dotted(id: &str) -> bool {
    id.len() <= 96
        && id.contains('.')
        && id.split('.').all(|part| {
            part.as_bytes().first().is_some_and(u8::is_ascii_lowercase)
                && part.bytes().all(|b| {
                    b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'-' | b'_')
                })
        })
}
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_identifier(id: String) -> bool {
    dotted(&id) && !id.starts_with("revenera.")
}

fn version(v: &str) -> bool {
    v.len() <= 96
        && v.split('.').count() == 3
        && v.split('.').all(|s| {
            !s.is_empty()
                && (s.len() == 1 || !s.starts_with('0'))
                && s.bytes().all(|b| b.is_ascii_digit())
        })
}

const PROVIDERS: [&str; 4] = [
    "data.recent-reading",
    "data.shortcut-counts",
    "data.daily-recommendations",
    "data.source-ranking",
];
const VIEWS: [(&str, &[&str]); 5] = [
    ("view.continue-reading", &[PROVIDERS[0]]),
    ("view.action-group", &[PROVIDERS[1]]),
    ("view.comic-carousel", &[PROVIDERS[2], PROVIDERS[3]]),
    ("view.ranked-list", &[PROVIDERS[3]]),
    (
        "view.comic-grid",
        &[PROVIDERS[0], PROVIDERS[2], PROVIDERS[3]],
    ),
];
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_capabilities() -> Vec<String> {
    PROVIDERS
        .into_iter()
        .chain(VIEWS.iter().map(|&(v, _)| v))
        .map(String::from)
        .collect()
}
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_views() -> std::collections::HashMap<String, Vec<String>> {
    VIEWS
        .into_iter()
        .map(|(v, accepts)| (v.into(), accepts.iter().map(|s| s.to_string()).collect()))
        .collect()
}
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_permissions() -> std::collections::HashMap<String, String> {
    PROVIDERS
        .into_iter()
        .map(|p| (p.into(), provider_policy(p).unwrap().0.into()))
        .collect()
}
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_actions(capability: String) -> Vec<String> {
    provider_policy(&capability)
        .map(|(_, a)| a.iter().map(|s| s.to_string()).collect())
        .unwrap_or_default()
}

// Deserialize directly into structs: duplicate keys and unknown fields fail
// before a map could silently collapse them. Identifiers in v1 need no escapes.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_manifest(bytes: Vec<u8>, host: RvpHost) -> Result<RvpManifest, RvpError> {
    use RvpError::*;
    if !host.external_allowed {
        return Err(Channel);
    }
    if bytes.len() > 16384
        || bytes
            .iter()
            .any(|&b| !b.is_ascii_alphanumeric() && !b"[]{}\"-._,:".contains(&b))
    {
        return Err(Format);
    }
    let doc: RvpManifest = serde_json::from_slice(&bytes).map_err(|_| Format)?;
    if doc.manifest_version != 1 || doc.host_api_version != 1 {
        return Err(Host);
    }
    let mut ids = HashSet::new();
    if !rvp_identifier(doc.plugin_id.clone()) {
        return Err(Identity);
    }
    for name in doc
        .providers
        .iter()
        .map(|p| &p.provider_id)
        .chain(doc.components.iter().map(|v| &v.component_id))
    {
        if !dotted(name)
            || name.rsplit_once('.').map(|(parent, _)| parent) != Some(doc.plugin_id.as_str())
            || !ids.insert(name)
        {
            return Err(Identity);
        }
    }
    if !version(&doc.plugin_version) {
        return Err(Version);
    }
    let known = rvp_capabilities();
    let supported = |cap: &String| known.contains(cap) && host.capabilities.contains(cap);
    let mut declared = HashSet::new();
    for cap in doc
        .required_capabilities
        .iter()
        .chain(&doc.optional_capabilities)
    {
        if !dotted(cap) || !declared.insert(cap) {
            return Err(Capability);
        }
    }
    if !doc.required_capabilities.iter().all(supported) {
        return Err(Capability);
    }
    if doc.providers.is_empty() || doc.components.is_empty() {
        return Err(Format);
    }
    for p in &doc.providers {
        let (_, allowed) = provider_policy(&p.capability).ok_or(Provider)?;
        let mut seen = HashSet::new();
        if !declared.contains(&p.capability)
            || p.actions
                .iter()
                .any(|a| !allowed.contains(&a.as_str()) || !seen.insert(a))
        {
            return Err(Provider);
        }
    }
    if doc
        .components
        .iter()
        .any(|c| !declared.contains(&c.capability) || !c.capability.starts_with("view."))
    {
        return Err(Component);
    }
    let views = rvp_views();
    if !doc.components.iter().any(|c| {
        supported(&c.capability)
            && views.get(&c.capability).is_some_and(|accepted| {
                doc.providers
                    .iter()
                    .any(|p| supported(&p.capability) && accepted.contains(&p.capability))
            })
    }) {
        return Err(Component);
    }
    Ok(doc)
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_verify(bytes: Vec<u8>, host: RvpHost) -> Result<RvpPackage, RvpError> {
    if !host.external_allowed {
        return Err(RvpError::Channel);
    }
    let [manifest, key, sig] = archive::contents(&bytes)?;
    archive::verify(manifest, key, sig)?;
    Ok(RvpPackage {
        manifest: rvp_manifest(manifest.to_vec(), host)?,
        fingerprint: format!("{:x}", Sha256::digest(key)),
        digest: format!("{:x}", Sha256::digest(manifest)),
    })
}

#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_candidate(
    fingerprint: String,
    candidate: String,
    digest: String,
    pin: Option<RvpPin>,
) -> Result<(), RvpError> {
    if !version(&candidate) {
        return Err(RvpError::Version);
    }
    let Some(pin) = pin else {
        return Ok(());
    };
    if pin.fingerprint != fingerprint {
        return Err(RvpError::Publisher);
    }
    if !version(&pin.version) {
        return Err(RvpError::Version);
    }
    // Components have no leading zeroes. Compare arbitrary-length decimal
    // strings by length and then value, never by machine integer conversion.
    let components = |s: &str| {
        s.split('.')
            .map(|part| (part.len(), part.to_owned()))
            .collect::<Vec<_>>()
    };
    match components(&candidate).cmp(&components(&pin.version)) {
        Ordering::Greater => Ok(()),
        Ordering::Equal if !pin.installed && pin.digest == digest => Ok(()),
        _ => Err(RvpError::Downgrade),
    }
}

/// An unconfigured ranking may omit its source. Granting it requires one
/// live key. Callers pass None only when decoding already saved preferences.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_binding(
    capability: String,
    source: Option<String>,
    period: Option<String>,
    granted: bool,
    available: Option<Vec<String>>,
) -> bool {
    let valid = |s: &String| s.len() <= 128 && !crate::rules::blank(s);
    if capability != "data.source-ranking" {
        return provider_policy(&capability).is_some() && source.is_none() && period.is_none();
    }
    match source {
        None => !granted && period.is_none(),
        Some(key) => {
            valid(&key)
                && period.as_ref().is_none_or(valid)
                && (!granted || available.is_none_or(|keys| keys.contains(&key)))
        }
    }
}

#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
#[derive(Clone, Debug)]
pub struct RvpGrant {
    pub version: String,
    pub provider: String,
    pub capability: String,
    pub source: Option<String>,
    pub granted: bool,
    pub enabled: bool,
}

/// Match requests against the *currently configured* provider of one instance.
/// A stored source key is not consent. The requested permission is never
/// accepted as proof of which permission the signed provider holds.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn rvp_permits(
    current: RvpGrant,
    version: String,
    provider: String,
    permission: String,
    source: Option<String>,
) -> bool {
    current.enabled
        && current.granted
        && current.version == version
        && current.provider == provider
        && current.source == source
        && provider_policy(&current.capability).is_some_and(|(p, _)| p == permission)
        && rvp_binding(current.capability, source, None, true, None)
}
