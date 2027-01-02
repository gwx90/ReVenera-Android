use revenera_core::*;
const WEEKLY: &[u8] = include_bytes!("../../protocol/home/v1/signed/weekly-ranking-1.2.0.rvp");
const NEXT: &[u8] = include_bytes!("../../protocol/home/v1/signed/weekly-ranking-1.3.0.rvp");
const RECENT: &[u8] = include_bytes!("../../protocol/home/v1/signed/continue-reading-1.0.0.rvp");

fn host() -> RvpHost {
    RvpHost {
        external_allowed: true,
        capabilities: rvp_capabilities(),
    }
}
#[test]
fn real_packages_only_on_compatible_channels() {
    for bytes in [WEEKLY, NEXT, RECENT] {
        let package = rvp_verify(bytes.to_vec(), host()).unwrap();
        assert_eq!(package.digest.len(), 64);
        assert_eq!(package.fingerprint.len(), 64);
        assert_eq!(
            rvp_verify(
                bytes.to_vec(),
                RvpHost {
                    external_allowed: false,
                    ..host()
                }
            )
            .unwrap_err(),
            RvpError::Channel
        );
        assert_eq!(
            rvp_verify(
                bytes.to_vec(),
                RvpHost {
                    capabilities: vec![],
                    ..host()
                }
            )
            .unwrap_err(),
            RvpError::Capability
        );
    }
    let mut old = host();
    old.capabilities.retain(|x| x != "view.comic-grid");
    assert!(rvp_verify(WEEKLY.to_vec(), old).is_ok());
}
#[test]
fn validate_both_zip_headers_crc_content_and_end_of_file() {
    for n in [0, 1, 29, 64, WEEKLY.len() - 1] {
        assert!(rvp_verify(WEEKLY[..n].to_vec(), host()).is_err());
    }
    let mut padded = WEEKLY.to_vec();
    padded.push(0);
    assert!(rvp_verify(padded, host()).is_err());
    let central_name = WEEKLY
        .windows(13)
        .rposition(|s| s == b"publisher.der")
        .unwrap();
    for n in [0, 9, 18, 30, 110, central_name, WEEKLY.len() - 12] {
        let mut changed = WEEKLY.to_vec();
        changed[n] ^= 1;
        assert!(rvp_verify(changed, host()).is_err(), "byte {n}");
    }
}
#[test]
fn pins_survive_uninstall_and_unequal_version_lengths() {
    let pkg = rvp_verify(WEEKLY.to_vec(), host()).unwrap();
    let pin = RvpPin {
        version: pkg.manifest.plugin_version.clone(),
        fingerprint: pkg.fingerprint.clone(),
        digest: pkg.digest.clone(),
        installed: true,
    };
    let check = |version: &str, old: RvpPin| {
        rvp_candidate(
            pkg.fingerprint.clone(),
            version.into(),
            pkg.digest.clone(),
            Some(old),
        )
    };
    assert!(check("1.10.0", pin.clone()).is_ok());
    assert!(check("1.123456789012345678901234567890.0", pin.clone()).is_ok());
    assert!(check("1.2.0", pin.clone()).is_err());
    assert!(check(
        "1.2.0",
        RvpPin {
            installed: false,
            ..pin.clone()
        }
    )
    .is_ok());
    assert!(check(
        "1.2.0",
        RvpPin {
            installed: false,
            digest: "changed".into(),
            ..pin.clone()
        }
    )
    .is_err());
    assert!(check(
        "1.1.9",
        RvpPin {
            installed: false,
            ..pin.clone()
        }
    )
    .is_err());
    assert!(check(
        "2.0.0",
        RvpPin {
            fingerprint: "changed".into(),
            ..pin.clone()
        }
    )
    .is_err());
    assert!(check("2.01.0", pin).is_err());
}
#[test]
fn actions_are_bounded_by_the_provider_and_the_live_instance() {
    let a = ModuleAccess {
        instance: "A".into(),
        revision: "v1".into(),
        capability: "data.source-ranking".into(),
        scope: "alpha".into(),
        actions: vec!["query-ranking".into(), "resume".into()],
        enabled: true,
        granted: true,
    };
    let allowed = |live, action: &str, channel| {
        home_permits(a.clone(), Some(live), false, action.into(), channel)
    };
    assert!(allowed(a.clone(), "query-ranking", true));
    assert!(!allowed(a.clone(), "resume", true));
    assert!(!allowed(a.clone(), "query-ranking", false));
    assert!(!allowed(
        ModuleAccess {
            scope: "beta".into(),
            ..a.clone()
        },
        "query-ranking",
        true
    ));
    assert!(!allowed(
        ModuleAccess {
            granted: false,
            ..a.clone()
        },
        "query-ranking",
        true
    ));
}

#[test]
fn valid_crc_cannot_replace_a_signature() {
    let mut bytes = WEEKLY.to_vec();
    let offset = bytes
        .windows(13)
        .position(|s| s == b"signature.bin")
        .unwrap();
    let central = bytes
        .windows(13)
        .rposition(|s| s == b"signature.bin")
        .unwrap();
    let start = offset + 13;
    bytes[start + 1] ^= 1;
    let crc = crc32fast::hash(&bytes[start..start + 384]).to_le_bytes();
    bytes[offset - 16..offset - 12].copy_from_slice(&crc);
    bytes[central - 30..central - 26].copy_from_slice(&crc);
    assert_eq!(rvp_verify(bytes, host()).unwrap_err(), RvpError::Signature);
}
