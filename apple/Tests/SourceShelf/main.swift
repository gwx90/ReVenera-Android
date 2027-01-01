import Foundation

let files = FileManager.default
let directory = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
defer { try? files.removeItem(at: directory) }
let fixtures = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let key = Data(repeating: 71, count: 32)
let first = "b2_local"
let other = "b2_other"
let rank = SourceRequest(op: "rank", key: first, period: "day")
let fixture = try SourceRequest.read(fixtures.appendingPathComponent("source.js"))

func expect(_ code: String, _ request: SourceRequest, on shelf: SourceClient) throws {
    do {
        let _: SourceRanking = try shelf.perform(request)
        fatalError("Expected \(code)")
    } catch let error as SourceFailure {
        precondition(error.code == code, "Expected \(code), got \(error.code)")
    }
}

do {
    let shelf = try SourceClient(directory: directory, external: true, vaultKey: key)
    let empty: SourceState = try shelf.perform(SourceRequest(op: "state"))
    precondition(empty.external && empty.persistent && empty.items.isEmpty)
    let catalog: [SourceEntry] = try shelf.perform(SourceRequest(op: "catalog", url: "official"))
    precondition(!catalog.isEmpty)
    let preview: SourcePreview = try shelf.perform(fixture)
    let pending: SourceState = try shelf.perform(SourceRequest(op: "state"))
    precondition(pending.items.isEmpty && preview.key == first && !preview.update)
    let installed: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    precondition(installed.item(first)?.rankingProblem == SourceFailure("denied"))
    try expect("denied", rank, on: shelf)
    let _: SourceState = try shelf.perform(SourceRequest(op: "grant", key: first, value: true))
    try expect("login_required", rank, on: shelf)
    let login: SourceState = try shelf.perform(
        SourceRequest(op: "login", key: first, username: "fixture", password: "accept"))
    precondition(login.item(first)?.logged == true)
    let results: SourceRanking = try shelf.perform(rank)
    precondition(results.comics.first == SourceComic(id: "卷/二", title: "风向"))
    let next: SourcePreview = try shelf.perform(SourceRequest.read(fixtures.appendingPathComponent("second.js")))
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: next.ticket))
    let switched: SourceState = try shelf.perform(SourceRequest(op: "select", key: other))
    precondition(switched.current?.rankingProblem == SourceFailure("no_ranking"))
    let probe: SourceComic = try shelf.perform(SourceRequest(op: "probe", key: other))
    precondition(probe == SourceComic(id: "007", title: "另一部"))
    let _: SourceState = try shelf.perform(SourceRequest(op: "select", key: first))
    let original: SourceComic = try shelf.perform(SourceRequest(op: "probe", key: first))
    precondition(original == SourceComic(id: "007", title: "风眼"))
}

do {
    let shelf = try SourceClient(directory: directory, external: true, vaultKey: key)
    let restored: SourceState = try shelf.perform(SourceRequest(op: "state"))
    precondition(restored.current?.key == first && restored.current?.logged == true)
    let _: SourceRanking = try shelf.perform(rank)
    let loggedOut: SourceState = try shelf.perform(SourceRequest(op: "logout", key: first))
    precondition(loggedOut.item(first)?.logged == false)
    let _: SourceState = try shelf.perform(
        SourceRequest(op: "login", key: first, username: "fixture", password: "accept"))
    let update = fixture.script!.replacingOccurrences(of: "1.0.0", with: "1.0.1")
    let change: SourcePreview = try shelf.perform(SourceRequest(op: "prepare", script: update))
    precondition(change.update && change.key == first)
    let applied: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: change.ticket,
                                                              origins: change.origins))
    precondition(applied.current?.logged == false && applied.current?.granted == false)
    try expect("older_version", fixture, on: shelf)
    let _: SourceState = try shelf.perform(SourceRequest(op: "enable", key: first, value: false))
    try expect("disabled", rank, on: shelf)
    let removed: SourceState = try shelf.perform(SourceRequest(op: "remove", key: first))
    precondition(removed.item(first) == nil && removed.item(other) != nil)
}

do {
    let store = try SourceClient(directory: directory.appendingPathComponent("store"), external: false, vaultKey: Data())
    let state: SourceState = try store.perform(SourceRequest(op: "state"))
    precondition(!state.external && !state.persistent)
    do {
        let _: SourcePreview = try store.perform(fixture)
        fatalError("Store profile accepted an external source")
    } catch is SourceFailure {}
    let builtin: SourcePreview = try store.perform(SourceRequest(op: "prepare", builtin: "xkcd"))
    let installed: SourceState = try store.perform(SourceRequest(op: "commit", ticket: builtin.ticket))
    precondition(installed.item(builtin.key)?.builtin == "xkcd")
    try expect("denied", SourceRequest(op: "updates"), on: store)
    try expect("denied", SourceRequest(op: "script", key: builtin.key), on: store)
    try expect("denied", SourceRequest(op: "settings", key: builtin.key), on: store)
}
do {
    let shelf = try SourceClient(directory: directory.appendingPathComponent("web"), external: true, vaultKey: Data())
    let script = """
    class Sample extends ComicSource {
        key = "sample"
        name = "账号示例"
        version = "1.0.0"
        account = {
            loginWithCookies: { fields: ["token"], validate: v => v[0] === "accepted" },
            loginWithWebview: {
                url: "https://login.example.invalid/start",
                checkStatus: (url, title) => url.endsWith("/done") && title === "Done",
                onLoginSuccess: () => this.loadData("_localStorage").token === "accepted"
            }
        }
        categoryComics = { ranking: { load() { throw new Error("Login expired") } } }
    }
    """
    let preview: SourcePreview = try shelf.perform(SourceRequest(op: "prepare", script: script))
    let account = preview.key
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket,
        origins: ["https://login.example.invalid", "https://other.example.invalid"]))
    var web = SourceRequest(op: "web", key: account, url: "https://other.example.invalid/done",
                            cookies: "session=fixture", title: "Done", storage: ["token": "accepted"])
    try expect("invalid_origin", web, on: shelf)
    web.url = "https://login.example.invalid/done"
    let login: SourceState = try shelf.perform(web)
    precondition(login.current?.logged == true)
    let _: SourceState = try shelf.perform(SourceRequest(op: "grant", key: account, value: true))
    try expect("login_expired", SourceRequest(op: "rank", key: account), on: shelf)
    let expired: SourceState = try shelf.perform(SourceRequest(op: "state"))
    precondition(expired.current?.logged == false)
    let cookies: SourceState = try shelf.perform(SourceRequest(op: "cookies", key: account, values: ["accepted"]))
    precondition(cookies.current?.logged == true && cookies.current?.cookies == ["token"])
}
do {
    let shelf = try SourceClient(directory: directory.appendingPathComponent("prefs"), external: true, vaultKey: key)
    let fixture = """
    class Preferences extends ComicSource {
        key = "preferences"
        name = "源设置"
        version = "1.0.0"
        settings = {
            show: { type: "switch", title: "显示", default: false },
            layout: { type: "select", options: [{value:"one", text:"一"}, {value:"two", text:"二"}] },
            page: { type: "input", validator: "^[0-9]+$", default: "5" },
            apply: { type: "callback", buttonText: "应用", callback: () => this.saveData("applied", true) }
        }
        search = { load: () => ({ comics: [{ id: "1", title: this.loadData("applied") ? "done" : "ready" }] }) }
    }
    """
    let preview: SourcePreview = try shelf.perform(SourceRequest(op: "prepare", script: fixture))
    let source = preview.key
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    let script: SourceScript = try shelf.perform(SourceRequest(op: "script", key: source))
    precondition(script.script == fixture)
    try expect("wrong_source", SourceRequest(op: "prepare", key: source,
        script: script.script.replacingOccurrences(of: "preferences", with: "changed")), on: shelf)
    let fields: [SourceSetting] = try shelf.perform(SourceRequest(op: "settings", key: source))
    precondition(fields.count == 4 && fields[1].options.last?.value == "two")
    try expect("invalid_arguments", fields[2].saving("invalid", in: source), on: shelf)
    for (item, input) in zip(fields, ["true", "two", "123"]) {
        let changed: [SourceSetting] = try shelf.perform(item.saving(input, in: source))
        precondition(changed.first { $0.key == item.key }?.value == input)
    }
    let before: SourceComic = try shelf.perform(SourceRequest(op: "probe", key: source))
    precondition(before.title == "ready")
    let _: [SourceSetting] = try shelf.perform(fields[3].saving("", in: source))
    let after: SourceComic = try shelf.perform(SourceRequest(op: "probe", key: source))
    precondition(after.title == "done")
    let checks: SourceUpdates = try shelf.perform(SourceRequest(op: "updates"))
    precondition(checks.items.isEmpty && checks.failed.isEmpty)
}
do {
    let shelf = try SourceClient(directory: directory.appendingPathComponent("prefs"), external: true, vaultKey: key)
    let restored: [SourceSetting] = try shelf.perform(SourceRequest(op: "settings", key: "preferences"))
    precondition(restored.map { $0.value } == ["true", "two", "123", ""])
}
print("Source settings, script identity, updates, login methods, expiry, ranking, restart and store channel passed.")

do {
    let shelf = try SourceClient(directory: directory.appendingPathComponent("browse"), external: true, vaultKey: key)
    for file in ["second.js", "browse.js"] {
        let item: SourcePreview = try shelf.perform(SourceRequest.read(fixtures.appendingPathComponent(file)))
        let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: item.ticket))
    }
    let source = "f5_a"
    let menu: BrowseInfo = try shelf.perform(SourceRequest(op: "browseInfo", key: source))
    precondition(menu.search && menu.details && menu.read && menu.suggest)
    precondition(menu.filters.first?.options.map(\.id) == ["forward", "reverse"])
    let suggested: BrowseTags = try shelf.perform(SourceRequest(op: "suggest", key: source, keyword: "冒"))
    precondition(suggested.tags.contains("冒险"))

    let search = BrowseQuery(key: source, revision: 0, kind: .search, keyword: "风", options: ["forward"])
    var listing = BrowseListing()
    let start = listing.begin(search, lane: "search")
    let firstPage: BrowsePage = try shelf.perform(start.request)
    precondition(listing.accept(firstPage, for: start))
    precondition(listing.books.first?.title == "风眼" && listing.more)
    let second = listing.begin(search, lane: "search")
    let next: BrowsePage = try shelf.perform(second.request)
    precondition(listing.accept(next, for: second))
    precondition(listing.books.map(\.title) == ["风眼", "风向"] && !listing.more)
    let secondSource: BrowsePage = try shelf.perform(
        SourceRequest(op: "feed", key: other, kind: "search", keyword: "风", options: [], page: 1))
    let book = listing.books[0]
    let alternate = secondSource.comics[0]
    precondition(book.id == alternate.id && alternate.identity != book.identity)
    precondition(book.details && !alternate.details && alternate.title == "另一部")
    let selected: SourceState = try shelf.perform(SourceRequest(op: "state"))
    precondition(selected.selected == source)
    try expect("source_error", SourceRequest(op: "feed", key: source, kind: "search",
                                             keyword: "error", options: ["forward"]), on: shelf)

    let discovery = BrowseQuery(key: source, revision: 0, kind: .discover, channel: menu.discover[0].id)
    let initial = listing.begin(discovery, lane: "discover")
    let channel: BrowsePage = try shelf.perform(initial.request)
    precondition(listing.accept(channel, for: initial) && listing.more)
    let append = listing.begin(discovery, lane: "discover")
    precondition(append.request.cursor == "2:+/风")
    let end: BrowsePage = try shelf.perform(append.request)
    precondition(listing.accept(end, for: append) && listing.books.count == 2 && !listing.more)
    let category = menu.categories.first { $0.title.contains("冒险") }!
    let categoryInfo: BrowseInfo = try shelf.perform(
        SourceRequest(op: "browseInfo", key: source, channel: category.id))
    precondition(categoryInfo.categoryFilters.first?.options.last?.id == "reverse")
    let reverse: BrowsePage = try shelf.perform(
        SourceRequest(op: "feed", key: source, kind: "category", channel: category.id, options: ["reverse"]))
    precondition(reverse.comics.first?.title == "风向")
    let ranking = SourceRequest(op: "feed", key: source, kind: "rank", channel: "day", page: 1)
    try expect("denied", ranking, on: shelf)
    let _: SourceState = try shelf.perform(SourceRequest(op: "grant", key: source, value: true))
    let feed: BrowsePage = try shelf.perform(ranking)
    precondition(feed.comics.first?.identity == book.identity)

    let detail: BrowseDetail = try shelf.perform(SourceRequest(op: "detail", key: source, id: book.id))
    precondition(detail.author == "林舟" && detail.book.tags.contains("冒险"))
    precondition(detail.groups == ["上卷", "下卷"] && detail.rating == "4.5")
    precondition(detail.comments.count == 1 && detail.related.first?.title == "风向" && detail.thumbnails.count == 2)
    var seen = Set<Data>()
    for episode in detail.chapters {
        let chapter: BrowsePages = try shelf.perform(
            SourceRequest(op: "pages", key: source, id: book.id, chapter: episode.id, group: episode.group))
        precondition(chapter.images.count == 2)
        for reference in chapter.images {
            precondition(!reference.hasPrefix("data:"))
            let response: BrowseImage = try shelf.perform(SourceRequest(op: "image", key: source, url: reference))
            let bytes = Data(base64Encoded: response.bytes)!
            precondition(bytes.starts(with: [137, 80, 78, 71]))
            seen.insert(bytes)
        }
    }
    precondition(seen.count == 4)
    let _: SourceState = try shelf.perform(SourceRequest(op: "enable", key: source, value: false))
    try expect("disabled", ranking, on: shelf)
}
print("Browse bridge: simultaneous scopes, filters, cursor, rankings, details and four image pages passed.")
