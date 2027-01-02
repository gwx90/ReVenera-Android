use revenera_core::{media_cache_key, media_request, media_retry, media_scope_key};
use std::collections::HashMap;

#[test]
fn opaque_media_keys_distinguish_sources_chapters_roles_and_session_replacement() {
    let key = |source: &str, id: &str, chapter: Option<&str>, thumbnail| {
        media_cache_key(
            Some(source.into()),
            Some(id.into()),
            chapter.map(String::from),
            thumbnail,
            "https://img.invalid/a?secret=opaque".into(),
        )
    };
    let page = key("a", "卷:2", None, false);
    assert_eq!(page.len(), 64);
    assert!(!page.contains("opaque"));
    assert_eq!(page, key("a", "卷:2", None, false));
    assert_ne!(page, key("b", "卷:2", None, false));
    assert_ne!(page, key("a:卷", "2", None, false));
    assert_ne!(page, key("a", "卷:2", Some(""), false));
    assert_ne!(page, key("a", "卷:2", None, true));
    let scope =
        |script: &str, session: &str| media_scope_key(page.clone(), script.into(), session.into());
    assert_ne!(scope("a", "logged"), scope("b", "logged"));
    assert_ne!(scope("a", "logged"), scope("a", "fresh"));
}

#[test]
fn image_request_follows_script_method_and_owns_transport_headers() {
    let plan = media_request(
        "//img.invalid/cover".into(),
        "post".into(),
        HashMap::from([
            ("X-Page".into(), "007".into()),
            ("Host".into(), "unapproved.invalid".into()),
            ("Content-Length".into(), "1".into()),
            ("Connection".into(), "close".into()),
        ]),
        true,
        true,
    )
    .unwrap();
    assert_eq!(plan.url, "https://img.invalid/cover");
    assert_eq!(plan.method, "POST");
    assert_eq!(
        plan.headers,
        HashMap::from([
            ("content-type".into(), "application/json".into()),
            ("x-page".into(), "007".into())
        ])
    );
    let custom = media_request(
        plan.url.clone(),
        "POST".into(),
        HashMap::from([("Content-Type".into(), "application/vnd.test+json".into())]),
        true,
        true,
    )
    .unwrap();
    assert_eq!(custom.headers["content-type"], "application/vnd.test+json");
    let invalid = |url: &str, method: &str, headers, data| {
        media_request(url.into(), method.into(), headers, data, false).is_none()
    };
    for url in [
        "",
        "file:///book",
        "https://user:pass@img.invalid",
        "https:///no-host",
        r"https://img.invalid\path",
        "https://img.invalid\n",
    ] {
        assert!(invalid(url, "GET", HashMap::new(), false));
    }
    for headers in [
        HashMap::from([("X-A".into(), "line\r\nX-B: true".into())]),
        HashMap::from([("X A".into(), "broken".into())]),
        HashMap::from([("X-A".into(), "a".into()), ("x-a".into(), "b".into())]),
    ] {
        assert!(invalid(&plan.url, "GET", headers, false));
    }
    assert!(invalid(&plan.url, "GET", HashMap::new(), true));
    assert!(invalid(&plan.url, "CONNECT", HashMap::new(), false));
    assert!(!media_retry(-1));
    assert!(media_retry(0));
    assert!(media_retry(4));
    assert!(!media_retry(5));
}

#[test]
fn sprite_bounds_are_exclusive_and_invalid_suffixes_remain_literal() {
    use revenera_core::media_sprite;
    let box_ = media_sprite("opaque@key@x=12-21&y=0-4".into()).unwrap();
    assert_eq!(box_.original, "opaque@key");
    assert_eq!(
        (box_.left, box_.right, box_.top, box_.bottom),
        (12, 21, 0, 4)
    );
    for suffix in [
        "1-1&y=1-9",
        "1-3&y=2-1",
        "a-b&y=1-3",
        "0-1&y=0-2147483648",
        "0-1&y=1-3\n",
    ] {
        assert!(media_sprite(format!("key@x={suffix}")).is_none());
    }
}

#[test]
fn data_urls_use_the_same_media_whitelist_on_mobile_and_desktop() {
    let inline =
        |value: &str| media_request(value.into(), "GET".into(), HashMap::new(), false, false);
    assert_eq!(
        inline("data:image/jpeg;base64,AQID").unwrap().inline_bytes,
        Some(vec![1, 2, 3])
    );
    assert!(inline("data:image/svg+xml;base64,AQID").is_none());
    assert!(inline("data:image/webp;base64,?").is_none());
}
