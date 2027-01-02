use revenera_core::{source_tag_category, tag_dictionary};

#[test]
fn source_tag_keys_keep_namespace_display_language_and_asset_order_separate() {
    let dictionary = tag_dictionary(
        r#"{"Rows":{"Custom":"自定义"},"Artist":{"zoo":"猫甲","sky":"蓝天","demo":"画师甲"},"group":{"demo":"团队甲"},"female":{"blue sky":"天空","cloud":"云"},"ignored":5}"#.into(),
        false,
    ).unwrap();
    assert_eq!(dictionary.category("CUSTOM".into()), "自定义");
    assert_eq!(dictionary.translate("ARTIST:demo".into()), "画师甲");
    assert_eq!(
        dictionary.translate_in("demo".into(), "Groups".into()),
        "团队甲"
    );
    assert_eq!(dictionary.translate("Unknown:Demo".into()), "Unknown:Demo");
    assert_eq!(dictionary.translate("female:clouds:old".into()), "云");
    assert_eq!(dictionary.translate("old | cloud".into()), "云");
    assert_eq!(
        dictionary.lookup("甲".into(), Some("artists".into()), 2, false)[0].key,
        "zoo"
    );
    assert_eq!(
        dictionary.matches("artist:天".into())[0].namespace,
        "Artist"
    );
    assert_eq!(dictionary.matches("sky".into())[0].key, "sky");
    assert_eq!(dictionary.matches("sky".into())[1].key, "blue sky");
    assert_eq!(source_tag_category("Groups".into(), true), "團隊");
    assert!(tag_dictionary("[".into(), false).is_none());
}

#[test]
fn completion_caps_prefix_and_substring_hits_without_repeating_prefixes() {
    let entries = (0..300)
        .map(|i| format!(r#""blue {i}":"蓝{i}","sky blue {i}":"天蓝{i}""#))
        .collect::<Vec<_>>()
        .join(",");
    let dictionary = tag_dictionary(format!(r#"{{"female":{{{entries}}}}}"#), false).unwrap();
    let hits = dictionary.matches("blue".into());
    assert_eq!(hits.len(), 200);
    assert_eq!(hits[99].key, "blue 99");
    assert_eq!(hits[100].key, "sky blue 0");
    assert_eq!(hits[199].key, "sky blue 99");
}

#[test]
fn real_simplified_and_traditional_assets_are_interchangeable() {
    for (traditional, expected) in [(false, "汉语"), (true, "漢語")] {
        let bytes = if traditional {
            include_str!("../../core/common/src/main/assets/tags_tw.json")
        } else {
            include_str!("../../core/common/src/main/assets/tags.json")
        };
        let dictionary = tag_dictionary(bytes.into(), traditional).unwrap();
        assert_eq!(dictionary.translate("language:chinese".into()), expected);
        assert!(dictionary
            .matches(format!("language:{expected}"))
            .iter()
            .any(|hit| hit.key == "chinese"));
    }
}

#[test]
fn tag_selection_keeps_prior_terms_and_the_original_key() {
    let query = |replacement| {
        revenera_core::source_tag_query(
            "old sky".into(),
            "artist".into(),
            "blue sky".into(),
            replacement,
        )
    };
    assert_eq!(query(None), "old artist:'blue sky'");
    assert_eq!(query(Some("custom".into())), "old custom");
}
