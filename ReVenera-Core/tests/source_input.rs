use revenera_core::*;

#[test]
fn search_history_preserves_recent_old_entries_without_leaking_links() {
    let mut old = vec![
        "  风 ".into(),
        "风".into(),
        "Rain".into(),
        "rain".into(),
        "".into(),
    ];
    old.extend((1..70).map(|n| n.to_string()));
    let loaded = search_history(old, None, None, false);
    assert_eq!(loaded.len(), 50);
    assert_eq!(loaded[..4], ["风", "Rain", "rain", "1"]);
    assert_eq!(loaded[49], "47");
    for invalid in [
        "https://example.org/?key=private",
        "mixed https://example.org/",
        "a\nb",
        "  ",
        &"漫".repeat(257),
    ] {
        assert_eq!(
            search_history(loaded.clone(), Some(invalid.into()), None, false),
            loaded
        );
    }
    let newer = search_history(loaded, Some(" 47 ".into()), None, false);
    assert_eq!(newer[..3], ["47", "风", "Rain"]);
    let removed = search_history(newer, None, Some(" 风 ".into()), false);
    assert_eq!(removed.len(), 49);
    assert_eq!(removed[1], "Rain");
    assert!(search_history(removed, None, None, true).is_empty());
}

#[test]
fn source_link_requires_the_exact_authority_and_never_becomes_an_id() {
    let route = |value: &str| {
        source_match(
            value.into(),
            vec!["books.example".into()],
            Some("007".into()),
        )
    };
    assert_eq!(route("https://BOOKS.example/007"), "link");
    assert_eq!(route("vol:007"), "id");
    for rejected in [
        "https://books.example.other/007",
        "http://user@books.example/007",
        "http://books.example@evil.invalid/007",
        "file:///007",
        "http:/bad/007",
        "//other/007",
        "https://books.example\\@other/007",
    ] {
        assert!(source_is_link(rejected.into()));
        assert_eq!(route(rejected), "");
    }
    assert_eq!(source_match("007".into(), vec![], Some("[".into())), "");
    assert_eq!(source_setting_valid("[".into(), "hi".into()), None);
    assert_eq!(
        source_setting_valid("[0-9]+".into(), "abc99".into()),
        Some(true)
    );
    assert_eq!(
        source_setting_valid("^[0-9]+$".into(), "abc99".into()),
        Some(false)
    );
}

#[test]
fn language_fallback_and_search_modifiers_are_independent() {
    for (configured, system, locale, traditional) in [
        ("system", "zh-Hant", "zh_TW", true),
        ("zh_hk", "en", "zh_TW", true),
        ("zh-Hans-MO", "en", "zh_CN", false),
        ("EN-us", "zh", "en_US", false),
        ("", "pt-BR", "pt_BR", false),
        ("zh", "en", "zh_CN", false),
    ] {
        let lang = source_language(configured.into(), system.into());
        assert_eq!(lang.locale, locale);
        assert_eq!(lang.traditional, traditional);
        assert_eq!(lang.keys, [locale, &locale[..2]]);
    }
    assert!(source_language_filter("ehentai".into(), "雨".into()));
    assert!(!source_language_filter(
        "nhentai".into(),
        "language:japanese".into()
    ));
    assert!(!source_language_filter("f5_a".into(), "雨".into()));
}

#[test]
fn script_rows_keep_indices_and_blocking_never_reorders_results() {
    let books = source_books(r#"[{}, {"id":"007","subTitle":"Lin","tags":{"Style":["Water","Water"]},"language":"en","stars":4.5,"maxPage":4},{"id":8,"title":"Wind","description":"A lighthouse"}]"#.into());
    assert_eq!(books.len(), 2);
    assert_eq!(books[0].id, "007");
    assert_eq!(books[0].index, 1);
    assert_eq!(books[0].title, "007");
    assert_eq!(books[0].subtitle.as_deref(), Some("Lin"));
    assert_eq!(books[0].tags, ["Water"]);
    assert_eq!(books[0].stars, Some(4.5));
    assert_eq!(books[0].max_page, Some(4));
    assert_eq!(books[1].id, "8");
    let rows = || {
        books
            .iter()
            .map(|b| RuleComic {
                key: RuleBookKey {
                    source_key: "a".into(),
                    id: b.id.clone(),
                },
                title: b.title.clone(),
                subtitle: b.subtitle.clone().unwrap_or_default(),
                description: b.description.clone(),
                tags: b.tags.clone(),
            })
            .collect()
    };
    assert_eq!(source_visible(rows(), vec!["  ".into()]), [0, 1]);
    assert_eq!(source_visible(rows(), vec!["WATER".into()]), [1]);
    assert_eq!(source_visible(rows(), vec![" lightHouse  ".into()]), [0]);
    assert!(source_blocked("Hello!".into(), vec!["HELLO".into()]));
}

#[test]
fn only_callable_operations_unlock_complete_source_features() {
    let methods = [
        "search.loadNext",
        "comic.archive.getArchives",
        "favorites.loadNext",
        "account.loginWithCookies.validate",
    ];
    let caps = |multi| source_capabilities(methods.iter().map(|s| s.to_string()).collect(), multi);
    assert_eq!(caps(true), ["searchNext", "cookies"]);
    assert!(caps(false).iter().any(|v| v == "remote"));
    assert_eq!(
        source_error_code("Error: LOGIN EXPIRED".into()),
        "login_expired"
    );
    assert_eq!(source_error_code("Login Required".into()), "login_required");
    assert_eq!(source_error_code("timeout".into()), "source_error");
}
