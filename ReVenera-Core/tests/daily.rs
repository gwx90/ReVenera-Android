use revenera_core::*;

fn config() -> DailyConfig {
    DailyConfig {
        enabled: true,
        sources: vec![],
        tags: vec![],
        pages: vec![],
        search: None,
        language: "zh".into(),
        filter: "none".into(),
        day: 20000,
        seed: 0,
    }
}
fn endpoint(key: &str) -> DailyEndpoint {
    DailyEndpoint {
        key: key.into(),
        channels: vec![2, 5, 7],
        titles: vec!["New".into(), "Hot".into(), "Best".into()],
        categories: vec![" Comics ".into()],
        searchable: true,
    }
}
#[test]
fn source_selection_precedes_login_and_respects_explicitly_missing_sources() {
    let mut prefs = config();
    let keys = vec!["b".into(), "a".into(), "c".into(), "b".into()];
    assert_eq!(
        daily_sources(keys.clone(), vec!["a".into()], prefs.clone()),
        [0, 2]
    );
    prefs.sources = vec!["removed".into()];
    assert!(daily_sources(keys.clone(), vec![], prefs.clone()).is_empty());
    prefs.enabled = false;
    prefs.sources.clear();
    assert!(daily_sources(keys, vec![], prefs).is_empty());
}
#[test]
fn dates_logins_source_code_filters_and_search_scope_are_distinct() {
    let prefs = config();
    let mut src = DailyOrigin {
        key: "s".into(),
        version: "1".into(),
        digest: "code".into(),
        logged: Some(false),
    };
    let key = |prefs: DailyConfig, src: DailyOrigin| daily_cache_key(prefs, vec![src]);
    let original = key(prefs.clone(), src.clone());
    assert_eq!(original.len(), 64);
    for other in [
        DailyConfig {
            day: 20001,
            ..config()
        },
        DailyConfig {
            search: Some(vec![]),
            ..config()
        },
        DailyConfig {
            tags: vec!["a".into()],
            ..config()
        },
        DailyConfig {
            pages: vec!["a".into()],
            ..config()
        },
        DailyConfig {
            language: "en".into(),
            ..config()
        },
        DailyConfig {
            filter: "en".into(),
            ..config()
        },
    ] {
        assert_ne!(key(other, src.clone()), original);
    }
    src.logged = None;
    assert_ne!(key(config(), src.clone()), original);
    src.logged = Some(true);
    assert_ne!(key(config(), src.clone()), original);
    src.logged = Some(false);
    src.digest = "new".into();
    assert_ne!(key(config(), src), original);
}
#[test]
fn respect_pages_tags_and_search_opt_out_before_network() {
    let feeds = vec![endpoint("a"), endpoint("b")];
    let mut prefs = config();
    let requests = daily_requests(feeds.clone(), prefs.clone(), 0);
    assert_eq!(requests.len(), 2);
    assert!(requests.iter().all(|r| r.explore == Some(0)));
    prefs.pages = vec!["a#5".into(), "a#7".into()];
    assert_eq!(
        daily_requests(feeds.clone(), prefs.clone(), 0)
            .iter()
            .map(|r| r.explore)
            .collect::<Vec<_>>(),
        [Some(1), Some(2)]
    );
    prefs.tags = vec!["COMICS".into(), "unmatched".into()];
    prefs.search = Some(vec!["b".into()]);
    let work = daily_requests(feeds.clone(), prefs.clone(), 0);
    assert_eq!(work.len(), 3);
    assert!(work[0].tag != work[1].tag);
    assert!(work
        .iter()
        .any(|r| r.source == 1 && r.category.is_none() && r.tag == Some(1)));
    assert!(work
        .iter()
        .filter(|r| r.tag == Some(0))
        .all(|r| r.category == Some(0)));
    prefs.search = Some(vec![]);
    assert_eq!(daily_requests(feeds, prefs, 0).len(), 2);
    let many: Vec<_> = (0..10).map(|i| endpoint(&i.to_string())).collect();
    let first = daily_requests(many.clone(), config(), 0);
    assert_eq!(first.len(), 6);
    assert_eq!(first, daily_requests(many.clone(), config(), 0));
    assert_ne!(first, daily_requests(many, config(), 1));
}

#[test]
fn daily_input_is_bounded_even_for_a_large_source() {
    assert_eq!(daily_sample(3, 20000, 17, 99), [0, 1, 2]);
    let a = daily_sample(i32::MAX, -1, 0, 0);
    assert_eq!(a.len(), 24);
    assert_eq!(a[0], i32::MAX - 1);
    assert_eq!(a[1], 0);
    assert_ne!(a, daily_sample(i32::MAX, -1, 0, 1));
    assert!(daily_sample(-1, 0, 0, 0).is_empty());
}
