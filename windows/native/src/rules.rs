//! Translate the WinUI wire format to the same typed calls used by UniFFI clients.
use super::{layout, respond, Entry, Saved, INTERNAL, INVALID};
use revenera_core::{
    edit_layout, layout_can_add, layout_limit, layout_valid, reader_adjacent, reader_bookmark_key,
    reader_identity, reader_layers, reader_page, reader_page_number, reader_spread, reader_step,
    reader_target, LayoutChange, LayoutConfig, ReaderChapter, ReaderMark, ReaderTargetKind,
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
        Request::Target {
            chapters,
            marks,
            complete,
            selected,
        } => {
            let chapters = chapters
                .into_iter()
                .map(|c| ReaderChapter {
                    group: c.group,
                    id: c.id,
                    legacy: c.legacy,
                })
                .collect();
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
