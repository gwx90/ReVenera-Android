#![cfg(feature = "shelf")]
use revenera_core::SourceShelf;
use serde_json::{json, Value};
use std::sync::Arc;

const SOURCE: &str = include_str!("../../protocol/source/v1/source.js");
const SECOND: &str = include_str!("../../protocol/source/v1/second.js");
fn open(temp: &tempfile::TempDir, external: bool, key: Vec<u8>) -> Arc<SourceShelf> {
    SourceShelf::new(temp.path().display().to_string(), external, key).unwrap()
}
fn call(shelf: &SourceShelf, request: Value) -> Value {
    serde_json::from_str(&shelf.perform(request.to_string())).unwrap()
}
fn ok(shelf: &SourceShelf, request: Value) -> Value {
    let result = call(shelf, request);
    assert_eq!(result["ok"], true, "{}", result["error"]);
    result["data"].clone()
}
fn install(shelf: &SourceShelf, req: Value) -> Value {
    let preview = ok(shelf, req);
    ok(shelf, json!({"op":"commit","ticket":preview["ticket"]}))
}
fn fixture(shelf: &SourceShelf) {
    install(shelf, json!({"op":"prepare","script":SOURCE}));
    ok(shelf, json!({"op":"grant","key":"b2_local","value":true}));
}
fn login(shelf: &SourceShelf) {
    ok(
        shelf,
        json!({"op":"login","key":"b2_local","username":"fixture","password":"accept"}),
    );
}
#[test]
fn catalog_and_confirmation_are_inert_and_channel_policy_applies_after_restart() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![]);
    assert_eq!(
        call(&s, json!({"op":"probe","key":"b2_local"}))["error"],
        "no_source"
    );
    for cat in ["official", "community"] {
        let data = ok(&s, json!({"op":"catalog","url":cat}));
        assert!(data.as_array().unwrap().len() > 3);
        assert!(data[0]["url"].as_str().unwrap().starts_with("https://"));
    }
    let bad = ok(
        &s,
        json!({"op":"prepare","script":format!("throw new Error()\n{SOURCE}")}),
    );
    assert_eq!(ok(&s, json!({"op":"state"}))["items"], json!([]));
    assert_eq!(
        call(&s, json!({"op":"commit","ticket":bad["ticket"]}))["error"],
        "invalid_source"
    );
    assert_eq!(
        call(&s, json!({"op":"commit","ticket":bad["ticket"]}))["error"],
        "stale"
    );
    fixture(&s);
    let state = install(&s, json!({"op":"prepare","builtin":"xkcd"}));
    assert_eq!(state["items"][1]["ranking"], json!([]));
    assert_eq!(state["persistent"], false);
    login(&s);
    drop(s);
    let store = open(&dir, false, vec![]);
    assert_eq!(
        ok(&store, json!({"op":"state"}))["items"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
    for req in [
        json!({"op":"prepare","script":SOURCE}),
        json!({"op":"catalog","url":"official"}),
        json!({"op":"prepare","url":"https://test.invalid/a.js"}),
    ] {
        assert_eq!(call(&store, req)["error"], "denied");
    }
    assert_eq!(
        call(&store, json!({"op":"probe","key":"b2_local"}))["error"],
        "no_source"
    );
    assert_eq!(
        call(
            &store,
            json!({"op":"prepare","builtin":"xkcd","script":SOURCE})
        )["error"],
        "invalid_arguments"
    );
    drop(store);
    assert_eq!(
        ok(&open(&dir, true, vec![]), json!({"op":"state"}))["items"][0]["logged"],
        false
    );
}

#[test]
fn auth_and_grants_do_not_cross_sources_updates_or_logout() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![9; 32]);
    fixture(&s);
    let rank = json!({"op":"rank","key":"b2_local"});
    assert_eq!(call(&s, rank.clone())["error"], "login_required");
    assert_eq!(
        call(
            &s,
            json!({"op":"login","key":"b2_local","username":"fixture","password":"wrong"})
        )["error"],
        "login_failed"
    );
    login(&s);
    assert_eq!(
        ok(&s, json!({"op":"probe","key":"b2_local"})),
        json!({"id":"007","title":"风眼"})
    );
    let second = install(&s, json!({"op":"prepare","script":SECOND}));
    assert_eq!(second["selected"], "b2_other");
    assert_eq!(
        ok(&s, json!({"op":"probe","key":"b2_other"}))["title"],
        "另一部"
    );
    assert_eq!(
        call(&s, json!({"op":"rank","key":"b2_other"}))["error"],
        "denied"
    );
    ok(&s, json!({"op":"grant","key":"b2_other","value":true}));
    assert_eq!(
        call(&s, json!({"op":"rank","key":"b2_other"}))["error"],
        "no_ranking"
    );
    drop(s);
    assert_eq!(
        ok(&open(&dir, true, vec![4; 32]), json!({"op":"state"}))["items"][0]["logged"],
        false
    );
    let s = open(&dir, true, vec![9; 32]);
    assert_eq!(ok(&s, rank.clone())["comics"][0]["id"], "卷/二");
    assert_eq!(
        call(&s, json!({"op":"rank","key":"b2_local","period":"missing"}))["error"],
        "no_ranking"
    );
    ok(&s, json!({"op":"logout","key":"b2_local"}));
    assert_eq!(call(&s, rank.clone())["error"], "login_required");
    login(&s);
    for (script, key, error) in [
        (SECOND.to_owned(), "b2_local", "wrong_source"),
        (
            SOURCE.replace("1.0.0", "0.9.0"),
            "b2_local",
            "older_version",
        ),
    ] {
        assert_eq!(
            call(&s, json!({"op":"prepare","script":script,"key":key}))["error"],
            error
        );
    }
    let state = install(
        &s,
        json!({"op":"prepare","script":SOURCE.replace("1.0.0","2.0.0")}),
    );
    assert_eq!(state["items"][0]["logged"], false);
    assert_eq!(call(&s, rank.clone())["error"], "denied");
    let state = ok(&s, json!({"op":"enable","key":"b2_local","value":false}));
    assert_eq!(state["selected"], "b2_other");
    assert_eq!(call(&s, rank.clone())["error"], "disabled");
    ok(&s, json!({"op":"remove","key":"b2_local"}));
    assert_eq!(call(&s, rank)["error"], "no_source");
}

#[test]
fn web_login_requires_the_approved_site_and_session_contents_stay_private() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![2; 32]);
    let script = r#"class Web extends ComicSource {
        key = 'web'
        version = '1.0.1'
        name = 'Web'
        account = {
            loginWithCookies: {fields:['session'], validate: values=>values[0].length>5},
            loginWithWebview: {
                url:'https://site.invalid/login',
                checkStatus: (url,title)=>title==='Done',
                onLoginSuccess: ()=>Network.getCookies('https://site.invalid/')[0].value===this.loadData('_localStorage').token
            }
        }
        search = {load:()=>{throw new Error('Login expired')}}
    }"#;
    let state = install(&s, json!({"op":"prepare","script":script}));
    assert_eq!(state["items"][0]["cookies"], json!(["session"]));
    assert_eq!(
        call(&s, json!({"op":"cookies","key":"web","values":["x"]}))["error"],
        "login_failed"
    );
    ok(
        &s,
        json!({"op":"cookies","key":"web","values":["secret-cookie"]}),
    );
    ok(&s, json!({"op":"logout","key":"web"}));
    let mut web = json!({"op":"web","key":"web","url":"https://site.invalid.evil/","cookies":"session=private-value","title":"Done","storage":{"token":"private-value"}});
    assert_eq!(call(&s, web.clone())["error"], "invalid_origin");
    web["url"] = json!("https://site.invalid/done");
    let state = ok(&s, web);
    assert_eq!(state["items"][0]["logged"], true);
    assert!(!state.to_string().contains("private-value"));
    assert!(!std::fs::read_to_string(dir.path().join("registry.json"))
        .unwrap()
        .contains("private-value"));
    drop(s);
    let s = open(&dir, true, vec![2; 32]);
    assert_eq!(
        call(&s, json!({"op":"probe","key":"web"}))["error"],
        "login_expired"
    );
    assert_eq!(ok(&s, json!({"op":"state"}))["items"][0]["logged"], false);
}

#[test]
fn unsupported_registry_and_invalid_key_are_never_overwritten() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("registry.json");
    assert!(SourceShelf::new(dir.path().display().to_string(), true, vec![1]).is_err());
    for content in ["{", r#"{"version":2,"selected":"","items":[]}"#] {
        std::fs::write(&path, content).unwrap();
        assert!(SourceShelf::new(dir.path().display().to_string(), true, vec![]).is_err());
        assert_eq!(std::fs::read_to_string(&path).unwrap(), content);
    }
}

#[test]
#[ignore = "opt-in live HTTPS check, does not require an account"]
fn public_xkcd() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, false, vec![]);
    install(&s, json!({"op":"prepare","builtin":"xkcd"}));
    let data = ok(&s, json!({"op":"probe","key":"xkcd"}));
    assert!(!data["title"].as_str().unwrap().is_empty());
    assert!(data["id"].as_str().unwrap().parse::<u32>().unwrap() > 0);
    // Published example from xkcd.com/json.html, stable across new issues.
    let hit = ok(
        &s,
        json!({"op":"feed","kind":"search","key":"xkcd","keyword":"#614"}),
    );
    assert_eq!(hit["comics"][0]["id"], "614");
    let info = ok(&s, json!({"op":"detail","key":"xkcd","id":"614"}));
    assert_eq!(info["book"]["title"], hit["comics"][0]["title"]);
    assert_eq!(info["chapters"][0]["id"], "");
    let pages = ok(
        &s,
        json!({"op":"pages","key":"xkcd","id":"614","chapter":""}),
    );
    let page = ok(
        &s,
        json!({"op":"image","key":"xkcd","url":pages["images"][0]}),
    );
    assert!(!page["bytes"].as_str().unwrap().is_empty());
    let favorite = ok(
        &s,
        json!({"op":"favorite","book":info["book"],"chapters":info["chapters"],"folder":"默认收藏"}),
    );
    assert_eq!(favorite["favorites"][0]["book"]["id"], "614");
    let state = ok(
        &s,
        json!({"op":"enqueue","book":info["book"],"chapters":info["chapters"]}),
    );
    let finished = ok(&s, json!({"op":"step","job":state["downloads"][0]["job"]}));
    assert_eq!(finished["downloads"][0]["status"], "complete");
    ok(&s, json!({"op":"clearCache"}));
    ok(&s, json!({"op":"remove","key":"xkcd"}));
    drop(s);
    let s = open(&dir, false, vec![]);
    let refs = ok(
        &s,
        json!({"op":"offlinePages","key":"xkcd","id":"614","chapter":"","group":""}),
    );
    assert_eq!(
        ok(
            &s,
            json!({"op":"image","key":"xkcd","url":refs["images"][0]})
        ),
        page
    );
}

#[test]
fn settings_are_scoped_validated_and_independent_of_login() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![1; 32]);
    let script = r#"class Configurable extends ComicSource {
        key = 'custom'
        version = '1.0.0'
        name = 'Settings'
        settings = {
            wide:{type:'switch',title:'宽屏',default:false},
            mode:{type:'select',options:[{value:1,text:'初始'},{value:'other',text:'其他'}]},
            input:{type:'input',validator:'^test-[0-9]+$'},
            fetch:{type:'callback',callback:()=>this.saveData('called','ok')},
            broken:{type:'callback'}
        }
        account = {login: () => true}
        search = {load:()=>({comics:[{id:this.loadSetting('mode'),title:[this.loadSetting('wide'),this.loadData('called')].join('-')}]})}
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    assert_eq!(
        ok(&s, json!({"op":"script","key":"custom"}))["script"],
        script
    );
    let settings = json!({"op":"settings","key":"custom"});
    let fields = ok(&s, settings.clone());
    assert_eq!(fields.as_array().unwrap().len(), 4);
    assert_eq!(fields[0]["value"], "false");
    assert_eq!(fields[1]["value"], "1");
    let change = |field: &str, input: &str| json!({"op":"setting","key":"custom","field":field,"input":input});
    for (field, input) in [
        ("wide", "yes"),
        ("input", "bad"),
        ("mode", "invalid"),
        ("broken", ""),
        ("__proto__", ""),
    ] {
        assert_eq!(call(&s, change(field, input))["error"], "invalid_arguments");
    }
    for (field, input) in [
        ("wide", "true"),
        ("input", "test-1843"),
        ("mode", "other"),
        ("fetch", ""),
    ] {
        ok(&s, change(field, input));
    }
    assert_eq!(
        ok(&s, json!({"op":"probe","key":"custom"})),
        json!({"id":"other","title":"true-ok"})
    );
    ok(
        &s,
        json!({"op":"login","key":"custom","username":"user","password":"dont-print"}),
    );
    ok(&s, json!({"op":"logout","key":"custom"}));
    let file = std::fs::read_to_string(dir.path().join("registry.json")).unwrap();
    assert!(!file.contains("test-1843"));
    drop(s);
    let fields = ok(&open(&dir, true, vec![1; 32]), settings.clone());
    assert_eq!(fields[0]["value"], "true");
    assert_eq!(fields[2]["value"], "test-1843");
    let restricted = open(&dir, false, vec![1; 32]);
    for req in [
        settings,
        change("wide", "false"),
        json!({"op":"updates"}),
        json!({"op":"script","key":"custom"}),
    ] {
        assert_eq!(call(&restricted, req)["error"], "denied");
    }
}

const BROWSE: &str = include_str!("../../protocol/source/v1/browse.js");
fn browse_fixture() -> (tempfile::TempDir, Arc<SourceShelf>) {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![7; 32]);
    install(&s, json!({"op":"prepare","script":BROWSE}));
    install(&s, json!({"op":"prepare","script":SECOND}));
    (dir, s)
}

#[test]
fn source_probe_and_feeds_agree_when_both_loaders_exist() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![]);
    let script = r#"class Dual extends ComicSource {
        name='Dual'
        key='dual'
        version='1.0.0'
        search={
            load() { throw Error('wrong search loader') },
            loadNext(q,opts,cursor) {
                if (cursor!==null) throw Error('expected a null cursor');
                return {comics:[{id:'s',title:'search'}]};
            }
        }
        categoryComics={ranking:{
            options:['week-Week'],
            loadWithNext() { throw Error('wrong rank loader') },
            load(period,page) {
                if (page!==1) throw Error('expected page one');
                return {comics:[{id:'r',title:period}]};
            }
        }}
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    let search = ok(
        &s,
        json!({"op":"feed","kind":"search","key":"dual","lastPage":null,"knownCursors":[]}),
    );
    assert_eq!(search["comics"][0]["id"], "s");
    assert_eq!(ok(&s, json!({"op":"probe","key":"dual"}))["id"], "s");
    ok(&s, json!({"op":"grant","key":"dual","value":true}));
    let rank = ok(
        &s,
        json!({"op":"feed","kind":"rank","key":"dual","channel":"week"}),
    );
    assert_eq!(rank["comics"][0]["id"], "r");
    assert_eq!(
        ok(&s, json!({"op":"rank","key":"dual"}))["comics"][0]["id"],
        "r"
    );
}

#[test]
fn browse_tag_actions_keep_namespace_category_options_and_raw_search() {
    let (_dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    assert_eq!(detail["tagTarget"], true);
    assert_eq!(detail["tagNamespaces"]["冒险"], "题材");
    // Existing history and filters use the flat labels. The two detail chips
    // must invoke the callback with the same raw keyword and different groups.
    assert_eq!(detail["book"]["tags"], json!(["冒险", "海洋"]));
    assert_eq!(detail["tagNamespaces"]["海洋"], "题材");
    let entries = &detail["tagEntries"];
    assert_eq!(entries[0]["label"], "冒险");
    for (i, group, kind) in [(1, "题材", "search"), (2, "风格", "category")] {
        let entry = &entries[i];
        assert_eq!(entry["keyword"], "海洋");
        assert_eq!(entry["label"], format!("{group} · 海洋"));
        let target = ok(
            &s,
            json!({"op":"tagTarget","key":"f5_a",
            "namespace":entry["namespace"],"keyword":entry["keyword"]}),
        );
        assert_eq!(target["kind"], kind);
        assert_eq!(target["keyword"], "海洋");
    }
    let target = ok(
        &s,
        json!({"op":"tagTarget","key":"f5_a","namespace":"题材","keyword":"冒险"}),
    );
    assert_eq!(
        target,
        json!({"kind":"category","channel":r#"["category","冒险","genre"]"#,
        "keyword":"冒险","options":["reverse"]})
    );
    let mut feed = target;
    feed["op"] = json!("feed");
    feed["key"] = json!("f5_a");
    assert_eq!(ok(&s, feed.clone())["comics"][0]["title"], "风向");
    feed["options"] = json!(["forward"]);
    assert_eq!(ok(&s, feed)["comics"][0]["title"], "风眼");
    for (key, tag) in [("f5_a", "海洋"), ("b2_other", "冒险")] {
        let target = ok(
            &s,
            json!({"op":"tagTarget","key":key,"keyword":tag,"namespace":"题材"}),
        );
        assert_eq!(
            target,
            json!({"kind":"search","channel":"","keyword":tag,"options":[]})
        );
    }
}

#[test]
fn bare_dynamic_tags_search_and_fixed_labels_keep_their_category_parameter() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![]);
    let script = r#"class CategoryTags extends ComicSource {
        name='Categories'
        key='tags'
        version='1.0.0'
        category={title:'Tags',parts:[
            {name:'Tags',type:'dynamic',loader(){return ['one',{label:'two',target:'category:two@2'}]}},
            {name:'Genres',type:'fixed',categories:['three'],groupParam:'3'},
            {name:'Author',type:'fixed',categories:['four'],itemType:'search_with_namespace'}
        ]}
        search={load(word){return {comics:[{id:word}]}}}
        categoryComics={load(_,param){return {comics:[{id:param}]}}}
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    let menu = ok(
        &s,
        json!({"op":"browseInfo","kind":"category","key":"tags"}),
    );
    for (index, expected) in ["one", "2", "3", "Author:four"].iter().enumerate() {
        let feed = ok(
            &s,
            json!({"op":"feed","kind":"category","key":"tags",
            "channel":menu["categories"][index]["id"]}),
        );
        assert_eq!(feed["comics"][0]["id"], *expected);
    }
}

#[test]
fn browse_checks_cursor_before_call_and_recovers_the_last_successful_page() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![]);
    let script = r#"
class Cycling extends ComicSource {
    name='Cycles'
    key='cycles'
    version='1.0.0'
    search={loadNext(term, opts, cursor) {
        if (term==='invalid') throw Error('must never be called');
        return {comics:[{id:'one'}],next:cursor==='A'?'B':'A',cursorPaged:false}
    }}
    category={parts:[{categories:[{label:'A',target:{page:'category',attributes:{
        category:'A',param:'genre',options:['reverse']}}}]}]}
    categoryComics={
        optionList:[{label:'Order',options:['forward-f','reverse-r']}],
        load(name,param,[order],page){
            if (name!=='A'||param!=='genre') throw Error('wrong category');
            return {comics:[{id:order}],maxPage:page===1?2:null};
        }
    }
}"#;
    install(&s, json!({"op":"prepare","script":script}));
    let mut search =
        json!({"op":"feed","kind":"search","key":"cycles","keyword":"invalid","page":2});
    assert_eq!(call(&s, search.clone())["error"], "invalid_arguments");
    search["keyword"] = json!("valid");
    search["cursor"] = json!("A");
    let second = ok(&s, search.clone());
    assert_eq!(second["cursor"], "B");
    search["page"] = json!(3);
    search["cursor"] = second["cursor"].clone();
    search["knownCursors"] = json!(["A", "B"]);
    let stop = ok(&s, search);
    assert_eq!(stop["cursor"], "");
    assert_eq!(stop["more"], false);

    let menu = ok(
        &s,
        json!({"op":"browseInfo","kind":"category","key":"cycles"}),
    );
    let mut category = json!({"op":"feed","kind":"category","key":"cycles",
        "channel":menu["categories"][0]["id"]});
    let first = ok(&s, category.clone());
    assert_eq!(first["comics"][0]["id"], "reverse");
    assert_eq!(first["lastPage"], 2);
    category["page"] = json!(2);
    category["lastPage"] = first["lastPage"].clone();
    category["options"] = json!(["forward"]);
    let end = ok(&s, category);
    assert_eq!(end["comics"][0]["id"], "forward");
    assert_eq!(end["more"], false);
}

#[test]
fn browse_preserves_source_options_paging_and_grants() {
    let (_dir, s) = browse_fixture();
    let meta = ok(&s, json!({"op":"browseInfo","key":"f5_a"}));
    assert_eq!(meta["categories"][0]["title"], "冒险");
    assert_eq!(meta["filters"][0]["value"], "forward");
    assert_eq!(meta["categoryFilters"][0]["options"][1]["title"], "倒序");
    assert_eq!(meta["suggest"], true);
    assert_eq!(
        ok(&s, json!({"op":"suggest","key":"f5_a","keyword":"冒"}))["tags"],
        json!(["冒险"])
    );
    let mut search = json!({"op":"feed","kind":"search","key":"f5_a","keyword":"风"});
    let first = ok(&s, search.clone());
    assert_eq!(first["comics"][0]["id"], "007");
    assert_eq!(first["comics"][0]["key"], "f5_a");
    assert_eq!(first["more"], true);
    search["page"] = json!(2);
    let second = ok(&s, search.clone());
    assert_eq!(second["comics"][0]["id"], "卷/二");
    assert_eq!(second["more"], false);
    search["page"] = json!(1);
    search["options"] = json!(["reverse"]);
    assert_eq!(ok(&s, search.clone())["comics"][0]["title"], "风向");
    search["options"] = json!(["undefined-choice"]);
    assert_eq!(call(&s, search)["error"], "invalid_arguments");
    let other = ok(
        &s,
        json!({"op":"feed","key":"b2_other","kind":"search","keyword":"风"}),
    );
    assert_eq!(
        other["comics"][0],
        json!({"key":"b2_other","id":"007","title":"另一部","subtitle":"","cover":"","tags":[],"details":false})
    );
    assert_eq!(
        call(&s, json!({"op":"detail","key":"b2_other","id":"007"}))["error"],
        "unsupported"
    );
    let mut explore =
        json!({"op":"feed","key":"f5_a","kind":"discover","channel":meta["discover"][0]["id"]});
    let a = ok(&s, explore.clone());
    assert_eq!(a["cursor"], "2:+/风");
    explore["cursor"] = a["cursor"].clone();
    explore["page"] = json!(2);
    assert_eq!(ok(&s, explore)["more"], false);
    let category = json!({"op":"feed","kind":"category","key":"f5_a","channel":meta["categories"][0]["id"],"options":["reverse"]});
    assert_eq!(ok(&s, category)["comics"][0]["title"], "风向");
    let rank = json!({"op":"feed","kind":"rank","key":"f5_a","channel":"day","page":2});
    assert_eq!(call(&s, rank.clone())["error"], "denied");
    ok(&s, json!({"op":"grant","key":"f5_a","value":true}));
    assert_eq!(ok(&s, rank.clone())["comics"][0]["title"], "风向");
    ok(&s, json!({"op":"grant","key":"f5_a","value":false}));
    assert_eq!(call(&s, rank)["error"], "denied");
}

#[test]
fn browse_opens_original_pages_by_chapter_and_rejects_cross_source_assets() {
    use base64::{engine::general_purpose::STANDARD, Engine};
    let (dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    assert_eq!(detail["book"]["tags"][0], "冒险");
    assert_eq!(detail["author"], "林舟");
    assert_eq!(detail["rating"], "4.5");
    assert_eq!(detail["comments"][0], "读者 · 期待下次出航。");
    assert_eq!(detail["related"][0]["id"], "卷/二");
    assert_eq!(
        detail["chapters"],
        json!([
        {"id":"01","group":"上卷","title":"启程"},{"id":"e/2","group":"下卷","title":"归途"}])
    );
    let pages = ok(
        &s,
        json!({"op":"pages","key":"f5_a","id":"007","group":"下卷","chapter":"e/2"}),
    );
    assert_eq!(pages["images"].as_array().unwrap().len(), 2);
    let one = ok(
        &s,
        json!({"op":"pages","key":"f5_a","id":"卷/二","chapter":""}),
    );
    assert_eq!(one["images"].as_array().unwrap().len(), 1);
    let image = json!({"op":"image","key":"f5_a","url":pages["images"][0]});
    let png = STANDARD
        .decode(ok(&s, image.clone())["bytes"].as_str().unwrap())
        .unwrap();
    assert_eq!(&png[..8], b"\x89PNG\r\n\x1a\n");
    #[cfg(feature = "comics")]
    {
        use std::io::Read;
        let fixture = include_bytes!("../../protocol/reading/chapters.cbz");
        let mut archive = zip::ZipArchive::new(std::io::Cursor::new(fixture)).unwrap();
        let mut expected = Vec::new();
        archive
            .by_name("卷二/第10话/2.png")
            .unwrap()
            .read_to_end(&mut expected)
            .unwrap();
        assert_eq!(png, expected);
    }
    assert_eq!(
        call(
            &s,
            json!({"op":"image","key":"b2_other","url":pages["images"][0]})
        )["error"],
        "stale"
    );
    assert_eq!(
        call(
            &s,
            json!({"op":"image","key":"f5_a","url":"https://unapproved.invalid/a"})
        )["error"],
        "stale"
    );
    install(&s, json!({"op":"prepare","script":BROWSE}));
    assert_eq!(call(&s, image)["error"], "stale");
    drop(s);
    let restricted = open(&dir, false, vec![7; 32]);
    assert_eq!(
        call(&restricted, json!({"op":"browseInfo","key":"f5_a"}))["error"],
        "no_source"
    );
}

#[test]
fn favorite_order_folders_and_updated_chapters_keep_book_and_source_identity() {
    let (dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    ok(&s, json!({"op":"folder","folder":"追更"}));
    for (key, id) in [("@local", "007"), ("f5_a", "007"), ("f5_a", "卷/二")] {
        ok(
            &s,
            json!({"op":"favorite","folder":"追更",
            "book":{"key":key,"id":id,"title":"同名"},"chapters":[detail["chapters"][0]]}),
        );
    }
    let added = ok(
        &s,
        json!({"op":"favorite","book":detail["book"],"folder":"默认收藏","copy":true}),
    );
    assert_eq!(added["favorites"].as_array().unwrap().len(), 4);
    for (order, index) in [("first", 0), ("last", 2), ("keep", 2)] {
        ok(&s, json!({"op":"order","order":order}));
        let state = ok(&s, json!({"op":"read","key":"f5_a","id":"007"}));
        let f = state["favorites"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|x| x["folder"] == "追更")
            .collect::<Vec<_>>();
        assert_eq!(f[index]["book"]["key"], "f5_a");
        assert_eq!(f[index]["book"]["id"], "007");
    }
    let checked = ok(&s, json!({"op":"checkUpdates"}));
    assert_eq!(checked["failures"], 0);
    let row = checked["favorites"]
        .as_array()
        .unwrap()
        .iter()
        .find(|v| v["book"]["key"] == "f5_a" && v["book"]["id"] == "007" && v["folder"] == "追更")
        .unwrap();
    assert_eq!(row["updated"], true);
    let fresh = open(&dir, true, vec![7; 32]);
    let state = ok(&fresh, json!({"op":"read","key":"f5_a","id":"007"}));
    assert!(state["favorites"]
        .as_array()
        .unwrap()
        .iter()
        .all(|v| v["updated"] == (v["book"]["id"] == "卷/二")));
    let moved = ok(
        &fresh,
        json!({"op":"favorite","book":detail["book"],"folder":"默认收藏","from":"追更"}),
    );
    assert_eq!(moved["favorites"].as_array().unwrap().len(), 3);
    assert_eq!(
        call(&fresh, json!({"op":"folder","folder":"  "}))["ok"],
        false
    );
    ok(&fresh, json!({"op":"removeFolder","folder":"追更"}));
    assert_eq!(
        ok(&fresh, json!({"op":"library"}))["favorites"]
            .as_array()
            .unwrap()
            .len(),
        3
    );
}

#[test]
fn download_checkpoints_offline_reopen_and_saved_page_survive_cache_eviction() {
    let (dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    let chapter = &detail["chapters"][1];
    let enqueue = json!({"op":"enqueue","book":detail["book"],"chapters":[chapter,chapter]});
    let state = ok(&s, enqueue.clone());
    let job = &state["downloads"][0]["job"];
    let step = json!({"op":"step","job":job});
    let pages = json!({"op":"offlinePages","key":"f5_a","id":"007","chapter":"e/2","group":"下卷"});
    assert_eq!(ok(&s, enqueue)["downloads"].as_array().unwrap().len(), 1);
    let half = ok(&s, step.clone());
    assert_eq!(half["downloads"][0]["done"], 1);
    assert_eq!(half["downloads"][0]["total"], 2);
    assert_eq!(call(&s, pages.clone())["ok"], false);
    ok(&s, json!({"op":"pause","job":job}));
    drop(s);
    let s = open(&dir, true, vec![7; 32]);
    assert_eq!(
        ok(&s, json!({"op":"library"}))["downloads"][0]["status"],
        "paused"
    );
    ok(&s, json!({"op":"resume","job":job}));
    let complete = ok(&s, step);
    assert_eq!(complete["downloads"][0]["status"], "complete");
    assert!(complete["cacheBytes"].as_u64().unwrap() > 0);
    let original = ok(
        &s,
        json!({"op":"pages","key":"f5_a","id":"007","chapter":"e/2"}),
    );
    let image = ok(
        &s,
        json!({"op":"image","key":"f5_a","url":original["images"][1]}),
    );
    let state = ok(
        &s,
        json!({"op":"picture","book":detail["book"],"chapter":chapter,"page":1,"url":original["images"][1]}),
    );
    let cover = &state["pictures"][0]["cover"];
    ok(&s, json!({"op":"remove","key":"f5_a"}));
    assert_eq!(ok(&s, json!({"op":"clearCache"}))["cacheBytes"], 0);
    drop(s);
    let s = open(&dir, false, vec![]);
    let offline = ok(&s, json!({"op":"offlineDetail","key":"f5_a","id":"007"}));
    assert_eq!(offline["chapters"], json!([chapter]));
    let saved = ok(&s, pages);
    let read = json!({"op":"image","key":"f5_a","url":saved["images"][1]});
    assert_eq!(ok(&s, read.clone()), image);
    assert_eq!(
        call(&s, json!({"op":"image","key":"other","url":cover}))["ok"],
        false
    );
    ok(&s, json!({"op":"cancelDownload","job":job}));
    assert_eq!(call(&s, read)["ok"], false);
    assert_eq!(
        ok(&s, json!({"op":"image","key":"f5_a","url":cover})),
        image
    );
    ok(
        &s,
        json!({"op":"removePicture","key":"f5_a","id":"007","chapter":chapter,"page":1}),
    );
    assert_eq!(
        call(&s, json!({"op":"image","key":"f5_a","url":cover}))["ok"],
        false
    );
}

#[test]
fn remote_favorites_use_android_folder_and_page_callbacks() {
    let (dir, s) = browse_fixture();
    assert_eq!(
        ok(&s, json!({"op":"browseInfo","key":"f5_a"}))["remote"],
        true
    );
    let folders = json!({"op":"remoteFolders","key":"f5_a","id":"007"});
    let page = json!({"op":"remoteList","key":"f5_a","folder":"later","page":1});
    assert_eq!(ok(&s, folders.clone())["folders"][1]["selected"], false);
    let change =
        json!({"op":"remoteFavorite","key":"f5_a","folder":"later","id":"007","enabled":true});
    ok(&s, change.clone());
    drop(s);
    let s = open(&dir, true, vec![7; 32]);
    assert_eq!(ok(&s, folders.clone())["folders"][1]["selected"], true);
    assert_eq!(ok(&s, page.clone())["comics"][0]["id"], "007");
    let mut remove = change;
    remove["enabled"] = json!(false);
    ok(&s, remove);
    assert_eq!(ok(&s, page)["comics"], json!([]));
    ok(&s, json!({"op":"remoteCreate","key":"f5_a","name":"旅行"}));
    let extra = ok(&s, folders);
    assert_eq!(extra["folders"][2]["title"], "旅行");
    ok(
        &s,
        json!({"op":"remoteDelete","key":"f5_a","folder":extra["folders"][2]["id"]}),
    );
}

#[test]
fn corrupted_or_missing_page_is_not_offered_and_can_be_repaired() {
    let (dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    let state = ok(
        &s,
        json!({"op":"enqueue","book":detail["book"],"chapters":detail["chapters"]}),
    );
    let job = &state["downloads"][1]["job"];
    let ordered = ok(&s, json!({"op":"prioritize","job":job}));
    assert_eq!(&ordered["downloads"][0]["job"], job);
    let step = json!({"op":"step","job":job});
    ok(&s, step.clone());
    ok(&s, step.clone());
    let pages = json!({"op":"offlinePages","key":"f5_a","id":"007","chapter":"e/2","group":"下卷"});
    let refs = ok(&s, pages.clone());
    let file = |n: usize| {
        dir.path().join("personal").join(format!(
            "page_{}",
            refs["images"][n]
                .as_str()
                .unwrap()
                .strip_prefix("offline:")
                .unwrap()
        ))
    };
    let mut data = std::fs::read(file(1)).unwrap();
    data[0] ^= 255;
    std::fs::write(file(1), data).unwrap();
    assert_eq!(
        call(
            &s,
            json!({"op":"image","key":"f5_a","url":refs["images"][1]})
        )["error"],
        "missing_page"
    );
    assert_eq!(call(&s, pages.clone())["ok"], false);
    let retry = ok(&s, json!({"op":"resume","job":job}));
    assert_eq!(retry["downloads"][0]["done"], 1);
    assert_eq!(ok(&s, step)["downloads"][0]["status"], "complete");
    std::fs::remove_file(file(0)).unwrap();
    drop(s);
    let s = open(&dir, true, vec![7; 32]);
    assert_eq!(call(&s, pages)["ok"], false);
    let state = ok(&s, json!({"op":"library"}));
    assert_eq!(state["downloads"][0]["status"], "failed");
    assert_eq!(state["downloads"][0]["done"], 0);
}

#[cfg(target_os = "linux")]
#[test]
fn write_quota_preserves_the_previous_checkpoint() {
    // Run the real write path in a separate process with a file size quota.
    // This needs neither a full machine disk nor elevated privileges.
    if let Some(path) = std::env::var_os("REVENERA_B3_QUOTA_CHILD") {
        let s = SourceShelf::new(path.into_string().unwrap(), true, vec![7; 32]).unwrap();
        let state = ok(&s, json!({"op":"library"}));
        let retry = ok(&s, json!({"op":"step","job":state["downloads"][0]["job"]}));
        assert_eq!(retry["downloads"][0]["error"], "storage");
        assert_eq!(retry["downloads"][0]["done"], 1);
        return;
    }
    let (dir, s) = browse_fixture();
    let info = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    let state = ok(
        &s,
        json!({"op":"enqueue","book":info["book"],"chapters":info["chapters"]}),
    );
    let step = json!({"op":"step","job":state["downloads"][0]["job"]});
    ok(&s, step.clone());
    drop(s);
    let manifest = dir.path().join("personal/library.json");
    let before = std::fs::read(&manifest).unwrap();
    let ran=std::process::Command::new("sh").args(["-c",r#"trap "" XFSZ; ulimit -f 1; exec "$0" --exact write_quota_preserves_the_previous_checkpoint"#])
        .arg(std::env::current_exe().unwrap()).env("REVENERA_B3_QUOTA_CHILD",dir.path()).output().unwrap();
    assert!(
        ran.status.success(),
        "{}",
        String::from_utf8_lossy(&ran.stdout)
    );
    assert_eq!(std::fs::read(manifest).unwrap(), before);
    let fresh = open(&dir, true, vec![7; 32]);
    assert_eq!(ok(&fresh, step)["downloads"][0]["status"], "complete");
}

#[test]
fn favorite_cover_reuses_only_an_already_loaded_image_and_survives_logout() {
    let (dir, s) = browse_fixture();
    let info = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    let image = json!({"op":"image","key":"f5_a","url":info["book"]["cover"]});
    ok(&s, image);
    let state = ok(
        &s,
        json!({"op":"favorite","folder":"默认收藏","book":info["book"]}),
    );
    let cover = &state["favorites"][0]["book"]["cover"];
    assert!(cover.as_str().unwrap().starts_with("offline:"));
    ok(&s, json!({"op":"logout","key":"f5_a"}));
    drop(s);
    let s = open(&dir, true, vec![7; 32]);
    let read = json!({"op":"image","key":"f5_a","url":cover});
    assert!(!ok(&s, read.clone())["bytes"].as_str().unwrap().is_empty());
    ok(
        &s,
        json!({"op":"unfavorite","key":"f5_a","id":"007","folder":"默认收藏"}),
    );
    assert_eq!(call(&s, read)["error"], "stale");
}

#[test]
fn folder_exchange_preserves_android_ids_without_resolving_paths_or_auto_following() {
    let (_dir, s) = browse_fixture();
    let content = json!({"name":"旅行","info":"Generated by Venera","comics":[
        {"target":"007","sourceKey":"f5_a","name":"风眼","author":"林舟","tags":["海洋"],"coverPath":"https://private.invalid/token"},
        {"id":"008","type":2,"name":"旧版"},
        {"id":"abc","sourceKey":"local","type":0,"name":"本地","coverPath":"../../not-a-file"}
    ]});
    let import = json!({"op":"importFolder","content":content.to_string()});
    let a = ok(&s, import.clone());
    assert_eq!(a["imported"], "旅行");
    assert_eq!(a["favorites"][1]["book"]["key"], "jm");
    assert_eq!(a["favorites"][2]["book"]["key"], "@local");
    assert!(a["favorites"]
        .as_array()
        .unwrap()
        .iter()
        .all(|f| f["following"] == false));
    let b = ok(&s, import);
    assert_ne!(b["imported"], "旅行");
    let export = ok(&s, json!({"op":"exportFolder","folder":"旅行"}));
    let file = export["content"].as_str().unwrap();
    assert!(!file.contains("private") && !file.contains("not-a-file"));
    let decoded: Value = serde_json::from_str(file).unwrap();
    assert_eq!(decoded["comics"][2]["sourceKey"], "local");
    assert_eq!(decoded["comics"][0]["tags"][0], "海洋");
    let mut bad = content;
    bad["comics"][1]["type"] = json!(77777);
    assert_eq!(
        call(&s, json!({"op":"importFolder","content":bad.to_string()}))["ok"],
        false
    );
    assert_eq!(ok(&s, json!({"op":"library"}))["revision"], b["revision"]);
}

#[test]
fn sync_refuses_an_unrelated_folder_and_preserves_read_order_across_batch_transfers() {
    let (_dir, s) = browse_fixture();
    for id in ["007", "卷/二"] {
        ok(
            &s,
            json!({"op":"remoteFavorite","key":"f5_a","folder":"later","id":id,"enabled":true}),
        );
    }
    let sync = json!({"op":"syncFolder","key":"f5_a","folder":"later","name":"同步"});
    let mut first = sync.clone();
    first["limit"] = json!(1);
    assert_eq!(ok(&s, first)["added"], 1);
    assert_eq!(ok(&s, sync.clone())["added"], 1);
    assert_eq!(ok(&s, sync.clone())["added"], 0);
    let mut conflict = sync.clone();
    conflict["folder"] = json!("main");
    assert_eq!(call(&s, conflict)["error"], "conflict");
    let mut transfer = json!({"op":"transfer","from":"同步","folder":"默认收藏","copy":true,
        "books":[{"key":"f5_a","id":"007"},{"key":"f5_a","id":"卷/二"}]});
    assert_eq!(
        ok(&s, transfer.clone())["favorites"]
            .as_array()
            .unwrap()
            .len(),
        4
    );
    transfer["copy"] = json!(false);
    assert_eq!(ok(&s, transfer)["favorites"].as_array().unwrap().len(), 2);
    ok(&s, json!({"op":"insert","value":"first"}));
    let add = ok(
        &s,
        json!({"op":"favorite","book":{"key":"@local","id":"X","title":"ABC"},"folder":"默认收藏"}),
    );
    assert_eq!(add["favorites"][0]["book"]["key"], "@local");
    ok(&s, json!({"op":"order","order":"first"}));
    let marked = ok(&s, json!({"op":"markRead","folder":"默认收藏"}));
    assert_eq!(marked["favorites"], add["favorites"]);
    ok(&s, json!({"op":"folder","folder":"同步","name":"另一份"}));
    let mut renamed = sync;
    renamed["name"] = json!("另一份");
    assert_eq!(ok(&s, renamed)["added"], 2);
}

#[test]
fn android_and_native_clients_export_the_same_folder_fields() {
    let (_dir, s) = browse_fixture();
    let file = include_str!("../../protocol/source/v1/favorites.json");
    let folder = ok(&s, json!({"op":"importFolder","content":file}));
    let saved = ok(&s, json!({"op":"exportFolder","folder":folder["imported"]}));
    let decode = |s: &str| serde_json::from_str::<Value>(s).unwrap();
    assert_eq!(decode(saved["content"].as_str().unwrap()), decode(file));
}

#[test]
fn failed_sync_does_not_claim_a_local_folder_and_dates_follow_android_calendar_order() {
    let (_dir, s) = browse_fixture();
    let request = json!({"op":"syncFolder","key":"no_such_source","folder":"test","name":"旅行"});
    assert_eq!(call(&s, request)["error"], "no_source");
    assert_eq!(
        ok(&s, json!({"op":"library"}))["folders"],
        json!(["默认收藏"])
    );
    let script = r#"class Dates extends ComicSource {
        key="dates";name="Dates";version="1.0.0";
        comic={loadInfo:()=>({title:"书",updateTime:"2026-2-10"}),loadEp:()=>({images:[]})}
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    ok(
        &s,
        json!({"op":"favorite","folder":"默认收藏","book":{"key":"dates","id":"007","title":"书"},
                  "chapters":[],"updateTime":"2026-2-9"}),
    );
    let result = ok(&s, json!({"op":"checkUpdates"}));
    assert_eq!(result["favorites"][0]["updated"], true);
    ok(&s, json!({"op":"markRead","key":"dates","id":"007"}));
    assert_eq!(
        ok(&s, json!({"op":"checkUpdates"}))["favorites"][0]["updated"],
        false
    );
}

#[test]
fn offline_chapter_order_ignores_selection_batches_and_download_priority() {
    let (dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    let enqueue = |i: usize| json!({"op":"enqueue","book":detail["book"],"chapters":[detail["chapters"][i]],"positions":[i]});
    for id in [1, 0] {
        ok(&s, enqueue(id));
    }
    let state = ok(&s, json!({"op":"library"}));
    for chapter in state["downloads"].as_array().unwrap() {
        for _ in 0..2 {
            ok(&s, json!({"op":"step","job":chapter["job"]}));
        }
    }
    drop(s);
    let s = open(&dir, true, vec![7; 32]);
    let offline = json!({"op":"offlineDetail","key":"f5_a","id":"007"});
    assert_eq!(ok(&s, offline.clone())["chapters"], detail["chapters"]);
    for chapter in state["downloads"].as_array().unwrap() {
        ok(&s, json!({"op":"cancelDownload","job":chapter["job"]}));
    }
    let state = ok(
        &s,
        json!({"op":"enqueue","book":detail["book"],"chapters":detail["chapters"]}),
    );
    ok(
        &s,
        json!({"op":"prioritize","job":state["downloads"][1]["job"]}),
    );
    for chapter in state["downloads"].as_array().unwrap().iter().rev() {
        for _ in 0..2 {
            ok(&s, json!({"op":"step","job":chapter["job"]}));
        }
    }
    assert_eq!(ok(&s, offline)["chapters"], detail["chapters"]);
}

#[test]
fn follow_date_uses_android_tag_aliases_and_rejects_invalid_days() {
    let (_dir, s) = browse_fixture();
    let script = r#"class Dates extends ComicSource {
        key="almanac";name="Dates";version="1.0.0";
        comic={loadInfo:id=>({title:"书",updateTime:id==="new"?"不可用":"2026-02-30",
                 tags:{"更新时间":[id==="new"?"2026年02月10日":"2026/02/09"]}}),
                 loadEp:()=>({images:[]})}
    }"#;
    install(&s, json!({"op":"prepare","script":script}));
    for id in ["new", "old"] {
        ok(
            &s,
            json!({"op":"favorite","folder":"默认收藏","book":{"key":"almanac","id":id,"title":"书"},
                  "chapters":[],"updateTime":"2026-02-09"}),
        );
    }
    let result = ok(&s, json!({"op":"checkUpdates"}));
    assert_eq!(result["favorites"][0]["updated"], true);
    assert_eq!(result["favorites"][1]["updated"], false);
}

#[test]
fn portable_backup_restores_progress_and_paused_plans_without_permission() {
    let (_dir, s) = browse_fixture();
    let detail = ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    ok(
        &s,
        json!({"op":"favorite","folder":"默认收藏","book":detail["book"]}),
    );
    ok(
        &s,
        json!({"op":"favorite","folder":"默认收藏","book":{"key":"@local","id":"old.pdf","title":"原书"}}),
    );
    let job = ok(
        &s,
        json!({"op":"enqueue","book":detail["book"],"chapters":[detail["chapters"][1]],"positions":[1]}),
    );
    ok(&s, json!({"op":"step","job":job["downloads"][0]["job"]}));
    let host = json!({"local":[{"id":"old.pdf","page":2,"total":7}],"preferences":{"start":"home","theme":"dark"}});
    let content = ok(&s, json!({"op":"backupExport","host":host}))["content"].clone();
    for forbidden in [
        "page_",
        "session",
        "cookie",
        "source.js",
        "data:image",
        "active",
        "offline:",
    ] {
        assert!(!content.as_str().unwrap().contains(forbidden));
    }
    let dir = tempfile::tempdir().unwrap();
    let t = open(&dir, false, vec![]);
    let inspect = || ok(&t, json!({"op":"backupInspect","content":content}));
    let preview = inspect();
    assert_eq!(preview["localFavorites"], json!(["old.pdf"]));
    assert_eq!(preview["host"]["local"][0]["page"], 2);
    assert_eq!(preview["summary"]["downloads"], 1);
    let apply = |rev: &Value| json!({"op":"backupApply","content":content,"revision":rev,"localMap":{"old.pdf":"new.pdf"}});
    ok(&t, json!({"op":"folder","folder":"本地"}));
    assert_eq!(call(&t, apply(&preview["revision"]))["error"], "conflict");
    for _ in 0..2 {
        let changed = ok(&t, apply(&inspect()["revision"]));
        assert_eq!(changed["favorites"][0]["following"], false);
        assert_eq!(changed["favorites"][1]["book"]["id"], "new.pdf");
        assert_eq!(changed["downloads"][0]["status"], "paused");
        assert_eq!(changed["downloads"][0]["done"], 0);
        assert_eq!(changed["downloads"].as_array().unwrap().len(), 1);
    }
    drop(t);
    let reopened = open(&dir, false, vec![]);
    assert_eq!(ok(&reopened, json!({"op":"state"}))["items"], json!([]));
    assert_eq!(
        ok(&reopened, json!({"op":"library"}))["downloads"][0]["chapter"]["id"],
        "e/2"
    );
    let filtered = ok(
        &s,
        json!({"op":"backupExport","host":host,"exclude":["history","preferences","downloads","favorites"]}),
    );
    let private = ok(
        &reopened,
        json!({"op":"backupInspect","content":filtered["content"]}),
    );
    for field in ["local", "online", "downloads", "favorites", "folders"] {
        assert_eq!(private["summary"][field], 0);
    }
    assert!(private["host"]["preferences"]["theme"].is_null());
}

#[test]
fn malformed_restore_does_not_change_the_library_or_activate_a_device_setting() {
    let (_dir, s) = browse_fixture();
    let original = ok(&s, json!({"op":"library"}));
    let saved = ok(&s, json!({"op":"backupExport","host":{}}));
    let mut v: Value = serde_json::from_str(saved["content"].as_str().unwrap()).unwrap();
    for data in [
        json!({"preferences":{"lock":false}}),
        json!({"local":[{"id":"../comic","page":1}]}),
        json!({"online":[{"book":"a","chapter":"x","page":1}]}),
        json!({"local":[{"id":"a","page":0}]}),
        json!({"local":[{"id":"a","page":8,"total":7}]}),
    ] {
        v["host"] = data;
        assert_eq!(
            call(
                &s,
                json!({"op":"backupApply","content":v.to_string(),"revision":0})
            )["ok"],
            false
        );
    }
    v["version"] = json!(91);
    assert_eq!(
        call(&s, json!({"op":"backupInspect","content":v.to_string()}))["error"],
        "unsupported"
    );
    assert_eq!(ok(&s, json!({"op":"library"})), original);
}

#[test]
fn offline_policy_is_device_only_and_prevents_webdav_requests() {
    let (dir, s) = browse_fixture();
    let options = ok(
        &s,
        json!({"op":"networkOptions","offline":true,"timeout":5}),
    );
    assert_eq!(options, json!({"offline":true,"timeout":5}));
    assert_eq!(
        call(&s, json!({"op":"networkOptions","timeout":2}))["ok"],
        false
    );
    assert_eq!(
        call(
            &s,
            json!({"op":"syncPull","url":"https://example.invalid/book.json"})
        )["error"],
        "offline"
    );
    ok(&s, json!({"op":"detail","key":"f5_a","id":"007"}));
    drop(s);
    let reopened = open(&dir, true, vec![7; 32]);
    assert_eq!(
        ok(&reopened, json!({"op":"networkOptions"})),
        json!({"offline":false,"timeout":10})
    );
}

#[test]
fn shared_reading_sample_survives_a_failed_commit_and_retry() {
    use std::fs;
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, false, vec![]);
    let content = include_str!("../../protocol/library/v1/reading.json");
    let old = ok(&s, json!({"op":"folder","folder":"保留"}));
    let view = ok(&s, json!({"op":"backupInspect","content":content}));
    assert_eq!(view["host"]["local"][0]["pageKey"], "卷二/第10话/10.png");
    assert_eq!(view["host"]["online"][0]["page"], 2);
    let request = json!({"op":"backupApply","content":content,"revision":view["revision"]});
    let file = dir.path().join("personal/library.json");
    let saved = file.with_extension("original");
    fs::rename(&file, &saved).unwrap();
    fs::create_dir(&file).unwrap();
    assert_eq!(call(&s, request.clone())["error"], "storage");
    assert_eq!(ok(&s, json!({"op":"library"}))["folders"], old["folders"]);
    fs::remove_dir(&file).unwrap();
    fs::rename(saved, file).unwrap();
    drop(s);
    let t = open(&dir, false, vec![]);
    let merged = ok(&t, request);
    assert_eq!(merged["favorites"].as_array().unwrap().len(), 2);
    assert_eq!(merged["downloads"][0]["status"], "paused");
    assert!(merged["folders"]
        .as_array()
        .unwrap()
        .contains(&json!("保留")));
}

#[test]
fn android_ordinals_are_bound_to_the_anonymous_position() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, false, vec![]);
    let mut content: Value =
        serde_json::from_str(include_str!("../../protocol/library/v1/reading.json")).unwrap();
    let row = &mut content["host"]["online"][0];
    row["chapter"] = json!("f77b1e29deb073eea42ed35a3095c88ccf242141dd9caae24431248785f3ecf0");
    row["android"] =
        json!({"key":"f5_a","id":"007","title":"风眼","eid":"e/2","group":2,"ep":1,"read":"2-1"});
    let inspect = |v: &Value| call(&s, json!({"op":"backupInspect","content":v.to_string()}));
    assert_eq!(inspect(&content)["ok"], true);
    for (field, bad) in [
        ("key", json!("other")),
        ("ep", json!(0)),
        ("token", json!("no")),
        ("eid", json!("other")),
    ] {
        let mut copy = content.clone();
        copy["host"]["online"][0]["android"][field] = bad;
        assert_eq!(inspect(&copy)["error"], "invalid_arguments");
    }
}

fn daily_request(s: &SourceShelf, tags: &[&str]) -> Value {
    let state = ok(s, json!({"op":"state"}));
    let origins: Vec<_> = state["items"].as_array().unwrap().iter().map(|item| {
        json!({"key":item["key"],"scriptDigest":item["scriptDigest"],"channel":"","logged":item["logged"]})
    }).collect();
    json!({"op":"homeDaily","origins":origins,"tags":tags,"day":20000,"seed":1,"batch":0,"lane":"daily-a"})
}

#[test]
fn daily_mixes_only_approved_sources_and_prefers_category_over_search() {
    let (_dir, s) = browse_fixture();
    let load = |tags: &[&str]| {
        let page = ok(&s, daily_request(&s, tags));
        assert_eq!(page["more"], false);
        assert_eq!(page["cursor"], "");
        page["comics"]
            .as_array()
            .unwrap()
            .iter()
            .map(|b| (b["key"].clone(), b["id"].clone()))
            .collect::<Vec<_>>()
    };
    let a = (json!("f5_a"), json!("007"));
    let b = (json!("b2_other"), json!("007"));
    assert_eq!(load(&[]), vec![a.clone()]);
    assert_eq!(load(&["冒险"]), vec![a.clone()]);
    let pair = load(&["风"]);
    assert_eq!(pair, load(&["风"]));
    assert_eq!(pair.len(), 2);
    assert!(pair.contains(&a) && pair.contains(&b));
    assert_eq!(load(&["error"]), vec![b]);
    assert_eq!(load(&["冒险", "海洋"]), vec![a]);
    let mut req = daily_request(&s, &["风"]);
    req["origins"]
        .as_array_mut()
        .unwrap()
        .retain(|x| x["key"] == "f5_a");
    assert_eq!(ok(&s, req.clone())["comics"].as_array().unwrap().len(), 1);
    req["origins"][0]["channel"] = json!("99");
    req["tags"] = json!([]);
    assert_eq!(call(&s, req)["error"], "missing_channel");
}

#[test]
fn daily_rejects_unavailable_modified_and_malformed_scopes() {
    let (dir, s) = browse_fixture();
    let request = daily_request(&s, &["风"]);
    for (field, value, code) in [
        ("logged", json!(true), "stale"),
        ("scriptDigest", json!("old"), "stale"),
        ("key", json!("other"), "no_source"),
    ] {
        let mut req = request.clone();
        req["origins"][1][field] = value;
        assert_eq!(call(&s, req)["error"], code);
    }
    let a = &request["origins"][0];
    for (field, value) in [
        ("tags", json!([" "])),
        ("tags", json!(vec!["x"; 33])),
        ("origins", json!([])),
        ("origins", json!([a, a])),
        ("batch", json!(-1)),
    ] {
        let mut req = request.clone();
        req[field] = value;
        assert_eq!(call(&s, req)["error"], "invalid_arguments");
    }
    ok(&s, json!({"op":"enable","key":"f5_a","value":false}));
    assert_eq!(call(&s, request.clone())["error"], "disabled");
    drop(s);
    let restricted = open(&dir, false, vec![7; 32]);
    assert_eq!(call(&restricted, request)["error"], "no_source");
}

#[test]
fn a_web_login_started_before_a_same_version_edit_cannot_reach_the_new_source() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![42; 32]);
    let script = include_str!("../../protocol/source/v1/web.js");
    let state = install(&s, json!({"op":"prepare","script":script}));
    let old = &state["items"][0]["scriptDigest"];
    let changed = install(
        &s,
        json!({"op":"prepare","script":format!("{script}\n// edit")}),
    );
    let new = &changed["items"][0]["scriptDigest"];
    assert_ne!(new, old);
    let mut web = json!({"op":"web","key":"sample","scriptDigest":old,
        "url":"https://login.example.invalid/done","title":"Done",
        "cookies":"","storage":{"token":"accepted"}});
    assert_eq!(call(&s, web.clone())["error"], "stale");
    assert_eq!(ok(&s, json!({"op":"state"}))["items"][0]["logged"], false);
    web["scriptDigest"] = new.clone();
    assert_eq!(ok(&s, web)["items"][0]["logged"], true);
    assert_eq!(
        call(&s, json!({"op":"logout","key":"sample","scriptDigest":old}))["error"],
        "stale"
    );
    assert_eq!(ok(&s, json!({"op":"state"}))["items"][0]["logged"], true);
}

#[test]
fn replacing_komga_base_rejects_open_login_form_even_on_the_same_host() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, false, vec![]);
    let server = |base: &str| {
        install(
            &s,
            json!({"op":"prepare","builtin":"komga","server":format!("https://books.invalid/{base}")}),
        )
    };
    let old = server("first");
    let new = server("second");
    let digest = &old["items"][0]["scriptDigest"];
    assert_ne!(digest, &new["items"][0]["scriptDigest"]);
    let request = json!({"op":"login", "key":"komga", "username":"reader", "password":"fixture",
                         "scriptDigest":digest});
    assert_eq!(call(&s, request)["error"], "stale");
}

#[test]
fn restore_confirmation_binds_scope_and_contents_and_skips_unmatched_stars() {
    let dir = tempfile::tempdir().unwrap();
    let shelf = open(&dir, false, vec![]);
    let content = include_str!("../../protocol/library/v1/reading.json");
    let preview = ok(
        &shelf,
        json!({"op":"backupInspect","content":content,"exclude":["history"]}),
    );
    assert!(preview["host"]["local"].is_null());
    assert_eq!(
        preview["fileHints"]["chapters.cbz"],
        "82222b9152c434029faddda653da23b0555f58e7c227c6a6641e6945fbaf1ac9"
    );
    assert_eq!(preview["omitsData"], true);
    let mut apply =
        json!({"op":"backupApply","content":content,"localMap":{},"revision":preview["revision"]});
    assert_eq!(call(&shelf, apply.clone())["error"], "conflict");
    apply["exclude"] = json!(["history"]);
    apply["content"] = json!(content.replace("风眼", "替换"));
    assert_eq!(call(&shelf, apply.clone())["error"], "conflict");
    apply["content"] = json!(content);
    let result = ok(&shelf, apply);
    assert_eq!(result["favorites"].as_array().unwrap().len(), 1);
    assert_eq!(result["favorites"][0]["book"]["key"], "f5_a");
}

#[test]
fn source8_direct_input_is_never_a_broadcast_query() {
    let (_dir, s) = browse_fixture();
    let state = ok(&s, json!({"op":"state"}));
    let source = &state["items"][0];
    assert_eq!(source["direct"], true);
    for term in ["007", "https://books.example/007"] {
        let r = ok(
            &s,
            json!({"op":"direct","key":"f5_a","keyword":term,"scriptDigest":source["scriptDigest"]}),
        );
        assert_eq!(r["id"], "007");
        assert_eq!(r["link"], term.contains("://"));
        assert_eq!(r["details"], true);
    }
    let url = "https://else.example/007?private=1";
    let no_match = ok(&s, json!({"op":"direct","key":"f5_a","keyword":url}));
    assert_eq!(no_match["link"], true);
    assert!(no_match["id"].is_null());
    for op in ["feed", "suggest"] {
        let r = call(
            &s,
            json!({"op":op,"kind":"search","key":"f5_a","keyword":url}),
        );
        assert_eq!(r["error"], "invalid_arguments");
        assert!(!r.to_string().contains("private"));
    }
    assert_eq!(
        call(
            &s,
            json!({"op":"direct","key":"f5_a","keyword":"007","scriptDigest":"old"})
        )["error"],
        "stale"
    );
}

#[test]
fn source8_language_is_per_request_and_never_changes_the_tag_target() {
    let (_dir, s) = browse_fixture();
    let request = |lang: &str| {
        ok(
            &s,
            json!({"op":"detail","key":"f5_a","id":"007","uiLanguage":lang}),
        )
    };
    for (lang, title) in [
        ("en-GB", "Genre · Ocean"),
        ("zh-HK", "題材 · 海洋"),
        ("zh-CN", "题材 · 海洋"),
    ] {
        let data = request(lang);
        let tags = data["tagEntries"].as_array().unwrap();
        let label = |name: &str| {
            tags.iter()
                .find(|v| v["namespace"] == name && v["keyword"] == "海洋")
                .unwrap()["label"]
                .as_str()
                .unwrap()
        };
        assert_eq!(label("题材"), title);
        assert_ne!(label("题材"), label("风格"));
    }
    let menu = ok(
        &s,
        json!({"op":"browseInfo","key":"f5_a","uiLanguage":"en-US"}),
    );
    assert_eq!(menu["ranking"], json!([{"id":"day","title":"Daily"}]));
    assert_eq!(menu["filters"][0]["title"], "Order");
    assert_eq!(menu["categories"][0]["title"], "Adventure");
    assert!(menu["categories"][0]["id"]
        .as_str()
        .unwrap()
        .contains("冒险"));
    assert_eq!(menu["filters"][0]["options"][1]["id"], "reverse");
}

#[test]
fn source8_login_switch_expiry_and_preferences_survive_reopen() {
    let (dir, s) = browse_fixture();
    let config = ok(
        &s,
        json!({"op":"setting","key":"f5_a","field":"wide","input":"true","uiLanguage":"en"}),
    );
    assert_eq!(config[0]["title"], "Wide");
    let me = |s: &SourceShelf| {
        ok(s,json!({"op":"feed","key":"f5_a","kind":"search","keyword":"whoami","uiLanguage":"en-US"}))["comics"][0]["title"].clone()
    };
    let login = |name: &str, pass: &str| {
        call(
            &s,
            json!({"op":"login","key":"f5_a","username":name,"password":pass}),
        )
    };
    assert_eq!(login("first", "accept")["ok"], true);
    assert_eq!(me(&s), "en_US/first/true");
    assert_eq!(login("second", "refuse")["error"], "login_failed");
    assert_eq!(me(&s), "en_US/first/true");
    assert_eq!(login("second", "accept")["ok"], true);
    drop(s);
    let s = open(&dir, true, vec![7; 32]);
    assert_eq!(me(&s), "en_US/second/true");
    assert_eq!(
        call(
            &s,
            json!({"op":"feed","key":"f5_a","kind":"search","keyword":"expired"})
        )["error"],
        "login_expired"
    );
    assert_eq!(me(&s), "en_US/guest/true");
}

#[test]
fn source8_same_login_flag_cannot_replay_another_accounts_continuation() {
    let (_dir, s) = browse_fixture();
    let switch = |name: &str| {
        ok(
            &s,
            json!({"op":"login","key":"f5_a","username":name,"password":"accept"}),
        )["items"][0]["sessionId"]
            .clone()
    };
    let request = |session: &Value, page: i32| json!({"op":"feed","key":"f5_a","kind":"search","keyword":"风","page":page,"sessionId":session});
    let first = switch("first");
    assert!(first.as_str().is_some_and(|id| !id.is_empty()));
    assert_eq!(ok(&s, request(&first, 1))["more"], true);
    let second = switch("second");
    assert_ne!(first, second);
    assert_eq!(call(&s, request(&first, 2))["error"], "stale");
    assert_eq!(ok(&s, request(&second, 1))["comics"][0]["id"], "007");
    ok(
        &s,
        json!({"op":"setting","key":"f5_a","field":"wide","input":"true"}),
    );
    assert_eq!(call(&s, request(&second, 2))["error"], "stale");
}

#[test]
fn source8_legacy_registry_and_builtin_links_do_not_require_network() {
    let (dir, s) = browse_fixture();
    drop(s);
    let path = dir.path().join("registry.json");
    let mut registry: Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    registry["items"][0]
        .as_object_mut()
        .unwrap()
        .remove("direct");
    std::fs::write(path, serde_json::to_vec(&registry).unwrap()).unwrap();
    let s = open(&dir, true, vec![7; 32]);
    assert_eq!(ok(&s, json!({"op":"state"}))["items"][0]["direct"], true);
    assert_eq!(
        ok(&s, json!({"op":"direct","key":"f5_a","keyword":"007"}))["id"],
        "007"
    );
    assert_eq!(
        call(&s, json!({"op":"detail","key":"b2_other","id":"007"}))["error"],
        "unsupported"
    );
    let s = open(&dir, false, vec![7; 32]);
    install(&s, json!({"op":"prepare","builtin":"xkcd"}));
    assert_eq!(
        ok(
            &s,
            json!({"op":"direct","key":"xkcd","keyword":"https://xkcd.com/614/"})
        )["id"],
        "614"
    );
    assert!(ok(
        &s,
        json!({"op":"direct","key":"xkcd","keyword":"https://books.example/007"})
    )["id"]
        .is_null());
}

#[test]
fn source8_bilingual_suggestions_only_call_the_selection_hook_on_a_real_tap() {
    let dir = tempfile::tempdir().unwrap();
    let s = open(&dir, true, vec![5; 32]);
    let source = r#"class Tags extends ComicSource {
        name='Tags'
        key='tags'
        version='1.0.0'
        search={enableTagsSuggestions:true,load:()=>({comics:[]}),
            onTagSuggestionSelected:(ns,key)=>{if(this.loadData('tapped'))throw Error();this.saveData('tapped',true);return ns+'='+key}}
        comic={enableTagsTranslate:true,loadInfo:()=>({title:'Demo',tags:{language:['chinese']}})}
    }"#;
    install(&s, json!({"op":"prepare","script":source}));
    for (language, label) in [("zh-CN", "汉语"), ("zh-TW", "漢語"), ("en", "chinese")] {
        let reply = ok(
            &s,
            json!({"op":"detail","key":"tags","id":"007","uiLanguage":language}),
        );
        assert_eq!(reply["tagEntries"][0]["keyword"], "chinese");
        assert_eq!(reply["tagEntries"][0]["label"], label);
    }
    let data = ok(
        &s,
        json!({"op":"suggest","key":"tags","keyword":"wind language:汉语","uiLanguage":"zh-CN"}),
    );
    let chosen = "wind language:chinese";
    assert!(data["customTags"]
        .as_array()
        .unwrap()
        .contains(&json!(chosen)));
    assert!(data["tagLabels"][chosen].as_str().unwrap().contains("汉语"));
    assert_eq!(
        call(
            &s,
            json!({"op":"tagInput","key":"tags","keyword":"language:unknown-key"})
        )["error"],
        "invalid_arguments"
    );
    assert_eq!(
        ok(&s, json!({"op":"tagInput","key":"tags","keyword":chosen}))["keyword"],
        "wind language=chinese"
    );
}

#[test]
fn source8_private_and_aggregate_drafts_never_reach_a_source() {
    let (_dir, s) = browse_fixture();
    let state = ok(&s, json!({"op":"state"}));
    assert_eq!(state["items"][0]["tagSuggestions"], true);
    let local = |query: &str, interactive: bool| {
        ok(
            &s,
            json!({"op":"suggest","key":"f5_a",
        "keyword":query,"localOnly":true,"interactive":interactive}),
        )
    };
    let scripted = ok(&s, json!({"op":"suggest","key":"f5_a","keyword":"draft"}));
    assert_eq!(scripted["tags"], json!(["script suggestion"]));
    for interactive in [false, true] {
        assert!(!local("draft", interactive)["tags"]
            .as_array()
            .unwrap()
            .contains(&json!("script suggestion")));
    }
    let entry = json!("wind language:chinese");
    let aggregate = local("wind language:汉语", false);
    assert!(aggregate["tags"].as_array().unwrap().contains(&entry));
    assert!(aggregate["customTags"].is_null());
    assert!(local("wind language:汉语", true)["customTags"]
        .as_array()
        .unwrap()
        .contains(&entry));
}
