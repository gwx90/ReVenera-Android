//! Shared v1 vectors also exercise the Android adapter through UniFFI.
use revenera_core::*;
use serde_json::{json, Value};

fn cases() -> Value {
    let data: Value =
        serde_json::from_str(include_str!("../../protocol/rules/v1/cases.json")).unwrap();
    assert_eq!(data["version"], 1);
    data
}

fn array(v: &Value) -> &[Value] {
    v.as_array().unwrap()
}

fn strings(v: &Value) -> Vec<String> {
    serde_json::from_value(v.clone()).unwrap()
}

fn text(v: &Value) -> String {
    v.as_str().unwrap().to_owned()
}

macro_rules! optional {
    ($field:expr) => {
        serde_json::from_value::<Option<_>>($field.clone()).unwrap()
    };
}

fn keys(v: &Value) -> Vec<RuleBookKey> {
    array(v)
        .iter()
        .map(|row| RuleBookKey {
            source_key: text(&row[0]),
            id: text(&row[1]),
        })
        .collect()
}

fn indices(v: &[i32], order: Vec<i32>) -> Vec<i32> {
    order.into_iter().map(|i| v[i as usize]).collect()
}

#[test]
fn shared_daily_rules() {
    let cases = cases();
    let fixtures = array(&cases["daily"]);
    assert!(!fixtures.is_empty());
    for f in fixtures {
        let name = &f["name"];
        let wave = array(&f["wave"]);
        let ids: Vec<_> = wave
            .iter()
            .map(|row| RuleBookKey {
                source_key: text(&row["source"]),
                id: text(&row["id"]),
            })
            .collect();
        let allowed = strings(&f["allowed"]);
        let order = daily_candidates(
            ids.clone(),
            keys(&f["selected"]),
            allowed.clone(),
            f["seed"].as_i64().unwrap() as i32,
        );
        assert_eq!(json!(order), f["candidates"], "{name}");
        let candidates = order
            .iter()
            .map(|&idx| {
                let row = &wave[idx as usize];
                RuleComic {
                    key: ids[idx as usize].clone(),
                    title: text(&row["title"]),
                    subtitle: optional!(row["subtitle"]).unwrap_or_default(),
                    description: optional!(row["description"]).unwrap_or_default(),
                    tags: optional!(row["tags"]).unwrap_or_default(),
                }
            })
            .collect();
        let eligible = indices(
            &order,
            daily_eligible(
                candidates,
                allowed,
                strings(&f["blocked"]),
                keys(&f["previous"]),
            ),
        );
        assert_eq!(json!(eligible), f["eligible"], "{name}");
        let books = eligible
            .iter()
            .map(|&idx| ids[idx as usize].clone())
            .collect();
        let picked = indices(
            &eligible,
            daily_picks(books, keys(&f["read"]), keys(&f["downloaded"])),
        );
        assert_eq!(json!(picked), f["picks"], "{name}");
    }
}

#[test]
fn shared_search_rules() {
    let cases = cases();
    let fixtures = array(&cases["search"]);
    assert!(!fixtures.is_empty());
    for f in fixtures {
        let name = &f["name"];
        let sources = search_sources(strings(&f["available"]), optional!(f["selected"]));
        assert_eq!(json!(sources), f["sources"], "{name}");
        let keyword = search_keyword(text(&f["source"]), text(&f["query"]), text(&f["language"]));
        assert_eq!(keyword, f["keyword"], "{name}");
        let selection = search_selection(strings(&f["defaults"]), strings(&f["initial"]));
        assert_eq!(json!(selection), f["selection"], "{name}");
        let more = search_has_more(
            f["cursor"].as_bool().unwrap(),
            optional!(f["next"]),
            f["page"].as_i64().unwrap() as i32,
            optional!(f["maxPage"]),
            f["items"].as_bool().unwrap(),
        );
        assert_eq!(more, f["more"], "{name}");
    }
}

#[test]
fn shared_chapter_rules() {
    let cases = cases();
    let fixtures = array(&cases["chapters"]);
    assert!(!fixtures.is_empty());
    for f in fixtures {
        for q in array(&f["lookups"]) {
            let chapters = array(&f["directory"])
                .iter()
                .map(|r| RuleChapter {
                    id: optional!(r[0]),
                    ep: r[1].as_i64().unwrap() as i32,
                    group: optional!(r[2]),
                })
                .collect();
            let found = locate_chapter(
                chapters,
                optional!(q[0]),
                q[1].as_i64().unwrap() as i32,
                optional!(q[2]),
            );
            assert_eq!(json!(found), q[3], "{} {q}", f["name"]);
        }
    }
}

#[test]
fn daily_caps_count_distinct_books_and_exclude_read_and_downloaded_before_picking() {
    use std::collections::HashSet;

    // Repeated waves and the same id from different sources. Include full and
    // overfull selections so subtracting the previous selection cannot wrap.
    let books: Vec<_> = (0..40)
        .map(|i| RuleBookKey {
            source_key: if i % 2 == 0 { "a" } else { "b" }.into(),
            id: (i / 2).to_string(),
        })
        .collect();
    let wave = [books.as_slice(), books.as_slice()].concat();
    for seed in -500i32..500 {
        let previous = &books[..seed.rem_euclid(27) as usize];
        let selected = [previous, previous].concat();
        let indices = daily_candidates(wave.clone(), selected, vec!["a".into(), "b".into()], seed);
        let candidates: Vec<_> = indices.iter().map(|&i| wave[i as usize].clone()).collect();
        let distinct: HashSet<_> = candidates.iter().collect();
        assert_eq!(distinct.len(), candidates.len(), "seed {seed}");
        assert_eq!(
            distinct.len(),
            24usize.saturating_sub(previous.len()),
            "seed {seed}"
        );
        assert!(
            previous.iter().all(|key| !distinct.contains(key)),
            "seed {seed}"
        );

        let picked = daily_picks(
            candidates.clone(),
            books[2..5].to_vec(),
            books[5..9].to_vec(),
        );
        let eligible = candidates
            .iter()
            .filter(|key| !books[2..9].contains(key))
            .count();
        assert_eq!(picked.len(), eligible.min(10), "seed {seed}");
        assert!(picked.windows(2).all(|w| w[0] < w[1]), "seed {seed}");
        for i in picked {
            assert!(
                !books[2..9].contains(&candidates[i as usize]),
                "seed {seed}"
            );
        }
    }
}
