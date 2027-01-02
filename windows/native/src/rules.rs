//! Translate the WinUI wire format to the same typed calls used by UniFFI clients.
use super::{layout, respond, Entry, Saved, INTERNAL, INVALID};
use revenera_core::{
    daily_refresh, edit_layout, home_local, home_permits, layout_can_add, layout_limit,
    layout_valid, reader_adjacent, reader_bookmark_key, reader_identity, reader_layers,
    reader_page, reader_page_number, reader_spread, reader_step, reader_target, HomeBook,
    LayoutChange, LayoutConfig, ModuleAccess, ReaderChapter, ReaderMark, ReaderTargetKind,
    RuleBookKey, RuleComic,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::BTreeMap;

type Layer = BTreeMap<String, Option<Value>>;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Chapter {
    group: String,
    id: String,
    legacy: String,
}

impl From<Chapter> for ReaderChapter {
    fn from(value: Chapter) -> Self {
        Self {
            group: value.group,
            id: value.id,
            legacy: value.legacy,
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Mark {
    key: String,
    page: i32,
}

#[derive(Deserialize)]
#[serde(
    tag = "op",
    rename_all = "camelCase",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    LayoutDefault {
        entries: Vec<Entry>,
    },
    HomePermits {
        rendered: Box<ModuleAccess>,
        current: Option<Box<ModuleAccess>>,
        editing: bool,
        action: String,
    },
    HomeLocal {
        books: Vec<HomeBook>,
        scope: String,
        unread_only: bool,
        ranking: bool,
        day: i32,
        seed: i32,
        limit: i32,
        batch: i32,
    },
    HomeOnline {
        books: Vec<RuleComic>,
        allowed: Vec<String>,
        blocked: Vec<String>,
        read: Vec<RuleBookKey>,
        downloaded: Vec<RuleBookKey>,
        ranking: bool,
        day: i32,
        seed: i32,
        limit: i32,
        batch: i32,
        #[serde(default)]
        previous: Vec<RuleBookKey>,
    },
    LayoutLimit,
    LayoutValid {
        saved: Saved,
        expected: Vec<String>,
    },
    CanAdd {
        saved: Saved,
        id: String,
        repeatable: bool,
    },
    Edit {
        saved: Saved,
        removable: Vec<String>,
        change: String,
        id: String,
        target: String,
    },
    Identity {
        first: String,
        second: String,
    },
    SearchHistory {
        entries: Vec<String>,
        add: Option<String>,
        remove: Option<String>,
        clear: bool,
    },
    SearchSources {
        available: Vec<String>,
        selected: Option<Vec<String>>,
    },
    SourceLanguageFilter {
        key: String,
        keyword: String,
    },
    SourceIsLink {
        text: String,
    },
    SourceBlocked {
        text: String,
        blocked: Vec<String>,
    },
    SourceVisible {
        books: Vec<RuleComic>,
        blocked: Vec<String>,
    },
    ReaderHistory {
        rows: Vec<revenera_core::ReaderEntry>,
        incoming: i32,
        private_mode: bool,
        deleted: Vec<String>,
    },
    ReaderTitle {
        source: String,
        id: String,
        title: String,
    },
    ChapterMarks {
        chapters: Vec<Chapter>,
        keys: Vec<String>,
        complete: bool,
    },
    ChapterIndex {
        chapters: Vec<Chapter>,
        key: String,
    },
    Target {
        chapters: Vec<Chapter>,
        marks: Vec<Mark>,
        complete: bool,
        selected: Option<i32>,
    },
    Turns {
        page: i32,
        total: i32,
        starts: Vec<i32>,
        columns: i32,
        can_previous: bool,
        can_next: bool,
    },
    Adjacent {
        index: i32,
        groups: Vec<String>,
    },
    Page {
        page: i32,
        total: i32,
    },
    Number {
        page: i32,
        from_one: bool,
        to_one: bool,
    },
    BackupCopies {
        entries: Vec<revenera_core::BackupCopy>,
        copies: Vec<revenera_core::BackupCopy>,
    },
    BackupPages {
        keys: Vec<String>,
        total: i32,
        entries: Vec<revenera_core::BackupPageRef>,
    },
    BookmarkKey {
        book: String,
        key: String,
        page: i32,
    },
    Preferences {
        global: Layer,
        device: Layer,
        book: Layer,
    },
}

fn run(bytes: &[u8]) -> Result<Vec<u8>, i32> {
    let result = match serde_json::from_slice(bytes).map_err(|_| INVALID)? {
        Request::LayoutDefault { entries } => {
            let resolved = layout(entries, None)?;
            json!({"schemaVersion": 1, "orderedIds": resolved.order, "hiddenIds": resolved.hidden})
        }
        // Both Windows channels currently ship only built-in Home modules.
        // The permission for installing external comic sources is unrelated.
        Request::HomePermits {
            rendered,
            current,
            editing,
            action,
        } => json!(home_permits(
            *rendered,
            current.map(|c| *c),
            editing,
            action,
            false
        )),
        Request::HomeLocal {
            books,
            scope,
            unread_only,
            ranking,
            day,
            seed,
            limit,
            batch,
        } => json!(home_local(
            books,
            scope,
            unread_only,
            ranking,
            day,
            seed,
            limit,
            batch
        )),
        Request::HomeOnline {
            books,
            allowed,
            blocked,
            read,
            downloaded,
            ranking,
            day,
            seed,
            limit,
            batch,
            previous,
        } => json!(daily_refresh(
            books, allowed, blocked, read, downloaded, ranking, day, seed, limit, batch, previous
        )),
        Request::LayoutLimit => json!(layout_limit()),
        Request::LayoutValid { saved, expected } => json!(layout_valid(saved.into(), expected)),
        Request::CanAdd {
            saved,
            id,
            repeatable,
        } => json!(layout_can_add(saved.into(), id, repeatable)),
        Request::Edit {
            saved,
            removable,
            change,
            id,
            target,
        } => {
            let change = match change.as_str() {
                "Hide" => LayoutChange::Hide,
                "Show" => LayoutChange::Show,
                "Move" => LayoutChange::Move,
                "Add" => LayoutChange::Add,
                "Copy" => LayoutChange::Copy,
                "Remove" => LayoutChange::Remove,
                _ => return Err(INVALID),
            };
            let current = LayoutConfig::from(saved);
            let editable = current.ordered_ids.clone();
            let edited = edit_layout(current, editable, removable, change, id, target);
            json!({"schemaVersion": edited.schema_version, "orderedIds": edited.ordered_ids, "hiddenIds": edited.hidden_ids})
        }
        Request::Identity { first, second } => json!(reader_identity(first, second)),
        Request::SearchHistory {
            entries,
            add,
            remove,
            clear,
        } => json!(revenera_core::search_history(entries, add, remove, clear)),
        Request::SearchSources {
            available,
            selected,
        } => json!(revenera_core::search_sources(available, selected)),
        Request::SourceLanguageFilter { key, keyword } => {
            json!(revenera_core::source_language_filter(key, keyword))
        }
        Request::SourceIsLink { text } => json!(revenera_core::source_is_link(text)),
        Request::SourceBlocked { text, blocked } => {
            json!(revenera_core::source_blocked(text, blocked))
        }
        Request::SourceVisible { books, blocked } => {
            json!(revenera_core::source_visible(books, blocked))
        }
        Request::ReaderHistory {
            rows,
            incoming,
            private_mode,
            deleted,
        } => json!(revenera_core::reader_history(
            rows,
            incoming,
            private_mode,
            deleted
        )),
        Request::ReaderTitle { source, id, title } => {
            json!(revenera_core::reader_title(source, id, title))
        }
        Request::ChapterMarks {
            chapters,
            keys,
            complete,
        } => json!(revenera_core::reader_chapter_marks(
            chapters.into_iter().map(Into::into).collect(),
            keys,
            complete
        )),
        Request::ChapterIndex { chapters, key } => json!(
            revenera_core::reader_positions(
                chapters.into_iter().map(Into::into).collect(),
                vec![key],
                false
            )[0]
        ),
        Request::Target {
            chapters,
            marks,
            complete,
            selected,
        } => {
            let chapters = chapters.into_iter().map(Into::into).collect();
            let marks = marks
                .into_iter()
                .map(|m| ReaderMark {
                    key: m.key,
                    page: m.page,
                })
                .collect();
            let target = reader_target(chapters, marks, complete, selected);
            let kind = match target.kind {
                ReaderTargetKind::Manual => "Manual",
                ReaderTargetKind::Unread => "Unread",
                ReaderTargetKind::Resumed => "Resumed",
                ReaderTargetKind::Missing => "Missing",
            };
            json!({"index": target.index, "page": target.page, "kind": kind})
        }
        Request::Turns {
            page,
            total,
            starts,
            columns,
            can_previous,
            can_next,
        } => {
            let spread = reader_spread(page, total, starts, columns, false);
            if spread.count == 0 {
                return Err(INVALID);
            }
            let previous = reader_step(
                spread.first,
                total,
                spread.previous - spread.first,
                false,
                can_previous,
                false,
            );
            let next = reader_step(spread.first, total, spread.count, false, false, can_next);
            json!({"count": spread.count, "previous": previous, "next": next, "automatic": spread.auto_next})
        }
        Request::Adjacent { index, groups } => {
            // WinUI stores volume names. Map them to opaque group numbers.
            let mut ids = std::collections::HashMap::new();
            let groups: Vec<_> = groups
                .into_iter()
                .enumerate()
                .map(|(i, name)| Some(*ids.entry(name).or_insert(i as i32)))
                .collect();
            json!({
                "previous": reader_adjacent(groups.clone(), index, -1),
                "next": reader_adjacent(groups, index, 1),
            })
        }
        Request::Page { page, total } => json!(reader_page(page, total)),
        Request::Number {
            page,
            from_one,
            to_one,
        } => json!(reader_page_number(page, from_one, to_one)),
        Request::BackupCopies { entries, copies } => {
            json!(revenera_core::backup_copy_plan(entries, copies))
        }
        Request::BackupPages {
            keys,
            total,
            entries,
        } => {
            json!(revenera_core::backup_pages(keys, total, entries))
        }
        Request::BookmarkKey { book, key, page } => json!(reader_bookmark_key(book, key, page)),
        Request::Preferences {
            global,
            device,
            book,
        } => {
            // The same C# record produces all three layers. Keep their field names
            // aligned without duplicating the platform's settings or enum types.
            if global.keys().ne(device.keys()) || global.keys().ne(book.keys()) {
                return Err(INVALID);
            }
            let names: Vec<_> = global.keys().cloned().collect();
            let values = reader_layers(
                global.into_values().collect(),
                device.into_values().collect(),
                book.into_values().collect(),
            );
            json!(names.into_iter().zip(values).collect::<Layer>())
        }
    };
    serde_json::to_vec(&result).map_err(|_| INTERNAL)
}

/// # Safety
/// The same contract as rv_layout_v1. Large source directories and escaped IDs
/// fit the same request ceiling as the existing source bridge.
#[no_mangle]
pub unsafe extern "C" fn rv_rules_v1(
    input: *const u8,
    length: usize,
    output: *mut u8,
    capacity: usize,
) -> i32 {
    unsafe {
        respond(
            input,
            length,
            output,
            capacity,
            super::sources::REQUEST_LIMIT,
            run,
        )
    }
}

#[test]
fn malformed_or_unknown_request_does_not_write() {
    let mut output = [77; 16];
    for request in [
        br#"{"op":"unknown"}"#.as_slice(),
        br#"{"op":"page","page":1}"#,
        b"",
    ] {
        assert_eq!(
            unsafe {
                rv_rules_v1(
                    request.as_ptr(),
                    request.len(),
                    output.as_mut_ptr(),
                    output.len(),
                )
            },
            INVALID
        );
        assert_eq!(output, [77; 16]);
    }
}

#[test]
fn backup_matches_and_pages_use_the_typed_rules() {
    let plan = run(br#"{"op":"backupCopies","entries":[{"id":"old","digest":"a"}],"copies":[{"id":"new","digest":"a"}]}"#).unwrap();
    assert_eq!(
        serde_json::from_slice::<Value>(&plan).unwrap()["targets"],
        json!([0])
    );
    let pages = run(br#"{"op":"backupPages","keys":["p/q","p/t"],"total":2,"entries":[{"key":"p/t","page":1},{"key":"x","page":1}]}"#).unwrap();
    assert_eq!(pages, b"[1,-1]");
}

#[cfg(test)]
mod home_tests {
    use super::*;

    fn call(request: Value) -> Value {
        serde_json::from_slice(&run(&serde_json::to_vec(&request).unwrap()).unwrap()).unwrap()
    }

    #[test]
    fn daily_batches_and_rank_ties_share_the_local_fixture() {
        let books: Vec<_> = ["d", "a", "c", "b"]
            .into_iter()
            .map(|id| {
                json!({
                    "source":"local", "id":id, "favorite":id!="a", "history":id=="a" || id=="c",
                    "read":id=="a" || id=="c", "opens": if id=="d" {1} else {2}
                })
            })
            .collect();
        let mut request = json!({"op":"homeLocal","books":books,"scope":"library","unreadOnly":false,
            "ranking":false,"day":20000,"seed":1,"limit":2,"batch":0});
        assert_eq!(call(request.clone()), json!({"indices":[3,2],"total":4}));
        request["batch"] = json!(1);
        assert_eq!(call(request.clone())["indices"], json!([0, 1]));
        request["ranking"] = json!(true);
        request["limit"] = json!(10);
        assert_eq!(call(request.clone())["indices"], json!([1, 3, 2, 0]));
        request["scope"] = json!("favorites");
        assert_eq!(call(request)["indices"], json!([3, 2, 0]));
    }

    #[test]
    fn daily_prefers_new_keys_but_keeps_source_rank_order() {
        let books: Vec<_> = ["a", "b"]
            .into_iter()
            .map(|source| {
                json!({"key":{"source_key":source,"id":"007"},
                       "title":"title","subtitle":"","description":"","tags":[]})
            })
            .collect();
        let mut request = json!({"op":"homeOnline","books":books,"allowed":["a","b"],
            "blocked":[],"read":[],"downloaded":[],"ranking":false,
            "day":20000,"seed":0,"limit":1,"batch":1});
        let first = call(request.clone())["indices"][0].as_u64().unwrap() as usize;
        request["previous"] = json!([books[first]["key"]]);
        assert_eq!(call(request.clone())["indices"], json!([1 - first]));
        request["ranking"] = json!(true);
        request["previous"] = json!([books[0]["key"]]);
        assert_eq!(call(request)["indices"], json!([0]));
    }

    #[test]
    fn built_in_only_bridge_cannot_be_switched_to_packages_by_the_request() {
        let module = json!({"instance":"a","capability":"data.source-ranking","scope":"src","revision":"1",
            "actions":["query-ranking"], "enabled":true,"granted":true});
        let mut request = json!({"op":"homePermits","rendered":module,"current":module,
            "editing":false, "action":"query-ranking"});
        assert_eq!(call(request.clone()), json!(false));
        request["externalAllowed"] = json!(true);
        assert_eq!(run(&serde_json::to_vec(&request).unwrap()), Err(INVALID));
    }
}
