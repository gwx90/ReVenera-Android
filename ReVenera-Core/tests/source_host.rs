use revenera_core::*;

#[test]
fn both_hosts_use_the_same_install_floor_and_android_hotfix_precedence() {
    for (newer, older) in [
        ("1.10", "1.2"),
        ("1.3.0-hotfix", "1.3.0"),
        ("1.3.0", "1.3.0-beta.10"),
        ("v1.0.0-beta.10", "1.0.0-beta.2"),
        ("1.2.4", "1.2.3.hotfix"),
    ] {
        assert!(source_newer(newer.into(), older.into()), "{newer}");
        assert!(!source_newer(older.into(), newer.into()), "{older}");
    }
    for version in ["bad", "1.0.1\n", "1.0.0+build"] {
        assert!(!source_newer(version.into(), "1.0.0".into()));
    }
    let check = |key: &str, version: &str, min: &str| {
        source_install(
            key.into(),
            version.into(),
            min.into(),
            Some("demo".into()),
            Some("1.0.0".into()),
            Some("demo".into()),
            Some("1.1.0".into()),
        )
    };
    assert_eq!(check("demo", "1.0.1", "").as_deref(), Some("older_version"));
    assert_eq!(
        check("demo", "1.1.0", "1.6.5-hotfix").as_deref(),
        Some("app_version")
    );
    assert_eq!(check("other", "2.0.0", "").as_deref(), Some("wrong_source"));
    assert_eq!(check("demo", "1.2.0", "1.6.5"), None);
}

#[test]
fn request_boundary_preserves_opaque_keys_and_rejects_non_protocol_calls() {
    for (op, args, expected) in [
        ("comic.loadEp", r#"["007","001"]"#, None),
        ("comic.loadEp", r#"["007",1]"#, Some("invalid_arguments")),
        ("search.loadNext", r#"["风", [], "0001"]"#, None),
        (
            "search.load",
            r#"["风", [], 2147483648]"#,
            Some("invalid_arguments"),
        ),
        (
            "account.login",
            r#"["account",null]"#,
            Some("invalid_arguments"),
        ),
        ("#snapshot", "[]", Some("unsupported")),
        ("saveData", "[]", Some("unsupported")),
    ] {
        assert_eq!(
            source_request_error(op.into(), args.into()).as_deref(),
            expected
        );
    }
}

#[test]
fn both_catalog_snapshots_resolve_the_same_files() {
    for (data,url,count) in [
        (include_str!("../../core/jsengine/src/main/assets/catalogs/venera.json"),"https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json",33),
        (include_str!("../../core/jsengine/src/main/assets/catalogs/community.json"),"https://raw.githubusercontent.com/Souitou-iop/venerax-configs-enhanced/main/index.json",48)
    ] {
        let desktop=source_catalog(data.into(),Some(url.into()),false).unwrap();
        assert_eq!(desktop.len(),count);
        let android=source_catalog(data.into(),Some(url.into()),true).unwrap();
        assert_eq!(serde_json::to_string(&desktop).unwrap(),serde_json::to_string(&android).unwrap());
        assert_eq!(source_catalog(data.into(),None,true).unwrap().len(),count);
    }
}
#[test]
fn login_plan_does_not_publish_refusals_or_old_writes() {
    let plan = |op: &str, expected: &str, accepted: bool| {
        source_write(op.into(), expected.into(), "B".into(), accepted, vec![])
    };
    assert!(plan("login", "A", true).is_none());
    assert!(plan("web", "B", false).is_none());
    for (op, account) in [
        ("logout", "delete"),
        ("cookies", "marker"),
        ("web", "marker"),
        ("login", "credentials"),
    ] {
        let p = plan(op, "B", true).unwrap();
        assert_eq!(p.account, account);
        assert!(p.rotate_media && p.clear_session);
    }
    assert!(source_relogin("search.load".into(), true, true, false));
    assert!(!source_relogin("search.load".into(), true, true, true));
    assert!(!source_relogin("account.login".into(), true, true, false));
    assert!(!source_relogin("search.load".into(), true, false, false));
    let allowed = |url: &str, c: Option<&str>| {
        source_web_allowed(
            "https://demo.invalid/start".into(),
            url.into(),
            c.map(str::to_string),
        )
    };
    assert!(allowed("https://DEMO.invalid:443/done", None));
    assert!(!allowed(
        "https://DEMO.invalid:443/done",
        Some("https://other.invalid")
    ));
    for url in [
        "http://demo.invalid",
        "https://demo.invalid:444/done",
        "https://demo.invalid.evil.invalid/done",
        "https://other@demo.invalid",
    ] {
        assert!(!allowed(url, None));
    }
}
