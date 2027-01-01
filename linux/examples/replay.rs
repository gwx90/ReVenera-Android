//! Offline C1 host. Consumes only the verified inputs, never the expected output.
use revenera_core::{resolve_layout, LayoutEntry};
use serde_json::{json, Value};
use std::{env, fs, path::PathBuf};

fn list(value: &Value) -> &[Value] {
    value.as_array().map_or(&[], Vec::as_slice)
}

fn result(
    slot: &Value,
    kind: Option<&str>,
    error: Option<&str>,
    items: &[Value],
    query: Value,
) -> Value {
    let mut commands = Vec::new();
    for item in items {
        let mut cmd = json!({"sourceKey":item["sourceKey"],"comicId":item["comicId"]});
        if let Some(position) = item.get("progress") {
            cmd["action"] = json!("resume");
            for key in ["chapterId", "chapterGroup", "episode", "page"] {
                cmd[key] = position[key].clone();
            }
        } else {
            assert_eq!(item["sourceKey"], slot["sourceKey"]);
            cmd["action"] = json!("open-details");
            for key in ["title", "cover"] {
                cmd[key] = item[key].clone();
            }
        }
        commands.push(cmd);
    }
    let state = if error.is_some() {
        "error"
    } else if items.is_empty() {
        "empty"
    } else {
        "ready"
    };
    let mut panel = json!({"instanceId":slot["instanceId"].as_str().unwrap_or("host"),
        "state":state,"error":error,"items":items,"commands":commands,"query":query});
    if !slot.is_null() {
        panel["sourceKey"] = slot["sourceKey"].clone();
    }
    if let Some(kind) = kind {
        panel["component"] = json!(kind);
    }
    panel
}

fn panel(slot: &Value, manifest: &Value, host: &Value, case: &Value, ranking: bool) -> Value {
    let version = case
        .get("manifestVersion")
        .filter(|_| ranking)
        .unwrap_or(&manifest["manifestVersion"]);
    if version != 1 || manifest["hostApiVersion"] != 1 {
        return result(slot, None, Some("future-manifest"), &[], Value::Null);
    }
    let lookup = |array: &str, key: &str| {
        list(&manifest[array])
            .iter()
            .find(|m| m[key] == slot[key])
            .unwrap()
    };
    let provider = lookup("providers", "providerId");
    let component = &lookup("components", "componentId")["capability"];
    let kind = match (provider["capability"].as_str(), component.as_str()) {
        (Some("data.recent-reading"), Some("view.continue-reading")) => "ContinueReading",
        (Some("data.source-ranking"), Some("view.ranked-list")) => "RankedList",
        (Some("data.source-ranking"), Some("view.comic-grid"))
            if list(&case["unsupported"]).contains(component)
                && list(&manifest["optionalCapabilities"]).contains(component) =>
        {
            "ComicList"
        }
        (Some("data.source-ranking"), Some("view.comic-grid")) => "ComicGrid",
        _ => panic!("incompatible C1 provider/component"),
    };
    let failure = |error| result(slot, Some(kind), Some(error), &[], Value::Null);
    let mut grant = json!({"version":manifest["pluginVersion"], "name":if ranking {"ranking.query"} else {"history.read"}});
    for key in ["pluginId", "providerId", "instanceId", "sourceKey"] {
        grant[key] = slot[key].clone();
    }
    if list(&case["deny"]).contains(&slot["instanceId"])
        || !(list(&case["grant"]).contains(&grant) || list(&host["grants"]).contains(&grant))
    {
        return failure("denied");
    }
    let actions = list(&provider["actions"]);
    if !ranking {
        assert!(actions.contains(&json!("resume")));
        let history = case.get("history").unwrap_or(&host["history"]);
        return result(slot, Some(kind), None, list(history), Value::Null);
    }
    assert!(actions.contains(&json!("query-ranking")) && actions.contains(&json!("open-details")));
    assert!(list(&slot["filters"]["period"]).contains(&json!("week")));
    let source = slot["sourceKey"].as_str().unwrap();
    let data = case["sources"]
        .get(source)
        .unwrap_or(&host["sources"][source]);
    if data.is_null() {
        return failure("missing-source");
    }
    let Some(items) = data["week"].as_array() else {
        return failure("no-week");
    };
    let query = json!({"action":"query-ranking","sourceKey":source,"filters":slot["filters"],"sort":slot["sort"]});
    result(slot, Some(kind), None, items, query)
}

fn main() {
    let mut args = env::args_os().skip(1);
    let dir = PathBuf::from(args.next().expect("C1 input directory"));
    let read = |name: &str| {
        serde_json::from_slice::<Value>(&fs::read(dir.join(format!("{name}.json"))).unwrap())
            .unwrap()
    };
    let host = read("host");
    let layout = read("layout");
    let manifests = [read("continue-reading"), read("weekly-ranking")];
    let mut out = json!({"suiteVersion":1,"cases":{}});
    for case in read("cases").as_array().unwrap() {
        let key = case["id"].as_str().unwrap();
        if case
            .get("layoutVersion")
            .unwrap_or(&layout["layoutVersion"])
            != 2
        {
            out["cases"][key] = json!([result(
                &Value::Null,
                None,
                Some("future-layout"),
                &[],
                Value::Null
            )]);
            continue;
        }
        let mut slots = layout["instances"].as_array().unwrap().clone();
        let mut entries = Vec::new();
        for slot in &mut slots {
            let id = slot["instanceId"].as_str().unwrap().to_owned();
            if let Some(changes) = case["instances"][&id].as_object() {
                slot.as_object_mut().unwrap().extend(changes.clone());
            }
            entries.push(LayoutEntry {
                id,
                hidden_by_default: slot["hidden"].as_bool().unwrap(),
            });
        }
        let visible = resolve_layout(entries, None).unwrap().visible_ids;
        let panels = visible
            .iter()
            .map(|id| {
                let slot = slots
                    .iter()
                    .find(|s| s["instanceId"] == id.as_str())
                    .unwrap();
                let manifest = manifests
                    .iter()
                    .find(|m| m["pluginId"] == slot["pluginId"])
                    .unwrap();
                panel(
                    slot,
                    manifest,
                    &host,
                    case,
                    manifest["pluginId"] == manifests[1]["pluginId"],
                )
            })
            .collect();
        out["cases"][key] = Value::Array(panels);
    }
    fs::write(
        args.next().expect("C1 result path"),
        serde_json::to_vec(&out).unwrap(),
    )
    .unwrap();
}
