import Foundation
import ReVeneraCore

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
    var prior = LocalModule(.sourceDaily)
    prior.chooseSource(first, period: nil)
    prior.approveScript(restored.current?.scriptDigest)
    precondition(prior.approves(restored.current?.scriptDigest))
    precondition(!prior.approves(applied.current?.scriptDigest))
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
    let script = try String(contentsOf: fixtures.appendingPathComponent("web.js"), encoding: .utf8)
    let preview: SourcePreview = try shelf.perform(SourceRequest(op: "prepare", script: script))
    let account = preview.key
    let browser: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket,
        origins: ["https://login.example.invalid", "https://other.example.invalid"]))
    var web = SourceRequest(op: "web", key: account, scriptDigest: browser.current!.scriptDigest,
                            url: "https://other.example.invalid/done",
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
    // An edit can leave the key, version and website unchanged.
    let edited: SourcePreview = try shelf.perform(SourceRequest(op: "prepare", script: script + "\n// edited"))
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: edited.ticket))
    try expect("stale", web, on: shelf)
    let clean: SourceState = try shelf.perform(SourceRequest(op: "state"))
    precondition(clean.current?.logged == false)
    web.scriptDigest = clean.current!.scriptDigest
    let confirmed: SourceState = try shelf.perform(web)
    precondition(confirmed.current?.logged == true)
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
    var shelf = try SourceClient(directory: directory.appendingPathComponent("search"), external: true, vaultKey: key)
    shelf.uiLanguage = "en-US"
    let preview: SourcePreview = try shelf.perform(SourceRequest.read(fixtures.appendingPathComponent("browse.js")))
    let installed: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    let source = installed.item("f5_a")!
    precondition(source.direct == true && source.sessionId?.isEmpty == false)
    for term in ["007", "https://books.example/007", "https://else.example/007"] {
        let target: BrowseDirect = try shelf.perform(SourceRequest(op: "direct", key: source.key, scriptDigest: source.scriptDigest,
                                                                  keyword: term, sessionId: source.sessionId))
        precondition(target.details && target.link == sourceIsLink(text: term))
        precondition(target.id == (term.contains("else.") ? nil : "007"))
    }
    let info: BrowseInfo = try shelf.perform(SourceRequest(op: "browseInfo", key: source.key))
    precondition(info.tags.contains("冒险") && info.tagLabels?["冒险"] == "Adventure")
    precondition(info.filters[0].title == "Order" && info.filters[0].options[1].id == "reverse")
    precondition(info.periods(for: source) == [BrowseChoice(id: "day", title: "Daily")])
    var legacy = info
    legacy.ranking = nil
    precondition(legacy.periods(for: source) == [BrowseChoice(id: "day", title: "日榜")])
    let tag = "wind language:chinese"
    precondition(source.tagSuggestions == true)
    let draft: BrowseTags = try shelf.perform(SourceRequest(op: "suggest", key: source.key, keyword: "draft"))
    precondition(draft.tags.contains("script suggestion"))
    let local: BrowseTags = try shelf.perform(SourceRequest(op: "suggest", key: source.key,
        keyword: "draft", localOnly: true))
    precondition(!local.tags.contains("script suggestion"))
    let aggregate: BrowseTags = try shelf.perform(SourceRequest(op: "suggest", key: source.key,
        keyword: tag, localOnly: true, interactive: false))
    precondition(aggregate.tags.contains(tag) && aggregate.customTags == nil)
    let suggestions: BrowseTags = try shelf.perform(SourceRequest(op: "suggest", key: source.key,
        scriptDigest: source.scriptDigest, keyword: tag, sessionId: source.sessionId))
    precondition(suggestions.tags.contains(tag) && suggestions.customTags?.contains(tag) == true)
    let input: BrowseTagInput = try shelf.perform(SourceRequest(op: "tagInput", key: source.key,
        scriptDigest: source.scriptDigest, keyword: tag, sessionId: source.sessionId))
    precondition(input.keyword == "wind language=chinese")
    let detail: BrowseDetail = try shelf.perform(SourceRequest(op: "detail", key: source.key, id: "007"))
    let ocean = detail.displayTags.filter { $0.keyword == "海洋" }
    precondition(ocean.map(\.label) == ["Genre · Ocean", "Style · Ocean"])
    let first: BrowseTagTarget = try shelf.perform(detail.target(for: ocean[0]))
    let second: BrowseTagTarget = try shelf.perform(detail.target(for: ocean[1]))
    precondition(first.kind == .search && second.kind == .category)
    let fields: [SourceSetting] = try shelf.perform(
        SourceRequest(op: "setting", key: source.key, field: "wide", input: "true", sessionId: source.sessionId))
    precondition(fields.first?.title == "Wide")
    func account(_ name: String, _ answer: String = "accept") -> SourceRequest {
        SourceRequest(op: "login", key: source.key, username: name, password: answer)
    }
    func identity(_ sessionId: String?) throws -> String {
        let page: BrowsePage = try shelf.perform(SourceRequest(op: "feed", key: source.key, kind: "search", keyword: "whoami",
                                                               page: 1, sessionId: sessionId))
        return page.comics[0].title
    }
    let signedIn: SourceState = try shelf.perform(account("first"))
    let old = signedIn.item(source.key)!.sessionId
    let page = SourceRequest(op: "feed", key: source.key, kind: "search", keyword: "风", page: 2, sessionId: old)
    try expect("login_failed", account("second", "refuse"), on: shelf)
    let retained = try identity(old)
    precondition(retained == "en_US/first/true")
    let switched: SourceState = try shelf.perform(account("second"))
    let session = switched.item(source.key)!.sessionId
    precondition(session != nil && session != old)
    try expect("stale", page, on: shelf)
    shelf.uiLanguage = "zh-Hant"
    let current = try identity(session)
    precondition(current == "zh_TW/second/true")
    try expect("login_expired", SourceRequest(op: "feed", key: source.key, kind: "search", keyword: "expired",
                                               sessionId: session), on: shelf)
    let guest = try identity(nil)
    precondition(guest == "zh_TW/guest/true")
    print("Apple: direct links and IDs, localized tag targets, account switch, stale page and expiry passed.")
}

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
    let allowed: SourceState = try shelf.perform(SourceRequest(op: "grant", key: source, value: true))
    let feed: BrowsePage = try shelf.perform(ranking)
    precondition(feed.comics.first?.identity == book.identity)

    // Exercise two live source instances with the same ID, actual discovery,
    // the ranking gate, filters, page order and independent revocation.
    let active = allowed.item(source)!
    var home = LocalLayout([])
    home.add(.sourceDaily)
    home.add(.sourceRanking)
    home.slots[0].chooseSource(source, period: nil)
    home.slots[0].limit = 1
    home.slots[1].chooseSource(source, period: "day")
    home.slots[0].approveScript(active.scriptDigest)
    home.slots[1].approveScript(active.scriptDigest)
    home.duplicate(home.slots[1].id)
    precondition(home.slots.count == 3 && !home.slots[2].authorized && home.slots[2].period == "day")
    home.slots[2].approveScript(active.scriptDigest)
    let encoded = try JSONEncoder().encode(home)
    let decoded = try JSONDecoder().decode(LocalLayout.self, from: encoded)
    precondition(decoded == home && decoded.visible.count == 3)
    let panels = home.slots.map { HomeSourceFeed(slot: $0, state: allowed, revisions: [source: 2], day: 20_000)! }
    func permit(_ i: Int, _ action: String, _ state: SourceState? = nil, revision: Int = 2) -> Bool {
        panels[i].permits(action, layout: home, editing: false, state: state ?? allowed,
                          revisions: [source: revision], day: 20_000)
    }
    precondition(permit(0, "read") && !permit(0, "query-ranking"))
    precondition(!permit(1, "query-ranking", selected))
    precondition(!permit(1, "open-details", revision: 3))
    precondition(permit(1, "query-ranking") && permit(2, "query-ranking"))
    var moduleList = BrowseListing()
    let moduleStart = moduleList.begin(try panels[1].query(), lane: "module-rank")
    let rows: BrowsePage = try shelf.perform(moduleStart.request)
    precondition(moduleList.accept(rows, for: moduleStart))
    let chapter = BrowseChapter(id: "1", title: "", group: "")
    var progress = BrowsePreferences()
    progress.record(book.identity, chapter: chapter, page: 2)
    let downloaded = SavedDownload(job: "job", book: book, chapter: chapter, status: "complete", error: "",
                                    done: 2, total: 2, bytes: 104)
    let chart = panels[1].select(moduleList.books, blocked: "", progress: progress, downloads: [downloaded], batch: 0)
    precondition(chart.rows.first?.id == book.identity && chart.rows.first?.rank == 1)
    let discoveryQuery = try panels[0].query(discover: menu.discover)
    precondition(discoveryQuery.key == source && discoveryQuery.channel == menu.discover[0].id)
    // Menus are only a projection of authorized Home responses. The editor
    // cannot make a request to populate an unapproved or copied instance.
    var menus = HomeSourceMenus()
    var menuLayout = home
    func choices(_ revision: Int = 2) -> [BrowseChoice] {
        menus.choices(menuLayout.slots[0], in: menuLayout, state: allowed, revisions: [source: revision], day: 20_000)
    }
    let nextChannel = BrowseChoice(id: "custom/2", title: "本月精选")
    let channels = menu.discover + [nextChannel]
    menus.remember(channels + [nextChannel], for: panels[0], in: menuLayout)
    precondition(choices() == channels && choices(3).isEmpty)
    menuLayout.slots[0].chooseChannel(nextChannel.id)
    precondition(choices().isEmpty && !menuLayout.slots[0].authorized)
    precondition(!menuLayout.permits("open-details", for: panels[0].slot))
    menuLayout.slots[0].approveScript(active.scriptDigest)
    let chosen = HomeSourceFeed(slot: menuLayout.slots[0], state: allowed, revisions: [source: 2], day: 20_000)!
    let channelQuery = try chosen.query(discover: channels)
    precondition(channelQuery.channel == nextChannel.id && choices().isEmpty)
    do {
        _ = try chosen.query(discover: menu.discover)
        preconditionFailure("The selected channel disappeared, so no other channel can be loaded")
    } catch let error as SourceFailure {
        precondition(error.code == "missing_channel")
    }
    let restoredMenu = try JSONDecoder().decode(LocalLayout.self, from: JSONEncoder().encode(menuLayout))
    precondition(restoredMenu.slots[0] == chosen.slot)
    var clone = restoredMenu
    clone.duplicate(chosen.slot.id)
    precondition(clone.slots.contains { $0.id != chosen.slot.id && $0.channel == nextChannel.id && !$0.authorized })
    menuLayout.slots[0].chooseSource("other", period: nil)
    precondition(menuLayout.slots[0].channel == nil && !menuLayout.slots[0].authorized)
    menuLayout = restoredMenu
    menuLayout.slots[0].chooseChannel(nil)
    precondition(!menuLayout.slots[0].authorized)
    print("Home channels: approved menus, pinned channels, revocation, duplicates, restart and removal passed.")

    func picks(_ batch: Int32, blocked: String = "", read: BrowsePreferences = BrowsePreferences(),
               downloads: [SavedDownload] = []) -> HomeSourceFeed.Result {
        panels[0].select(listing.books + [alternate], blocked: blocked, progress: read, downloads: downloads, batch: batch)
    }
    precondition(picks(0).more && picks(0).rows[0].id != picks(1).rows[0].id)
    precondition(picks(0, blocked: "风眼").rows.first?.id == listing.books[1].identity)
    precondition(picks(0, read: progress).rows.first?.id == listing.books[1].identity)
    precondition(picks(0, downloads: [downloaded]).rows.first?.id == listing.books[1].identity)
    try checkMixedHome(shelf, state: allowed, primary: book, second: alternate, channel: menu.discover[0].id,
                       read: progress, download: downloaded)
    home.slots[1].approveScript(nil)
    precondition(!permit(1, "open-details") && permit(2, "open-details"))
    home.slots[1].approveScript(active.scriptDigest)
    precondition(!permit(1, "open-details"))
    home.slots[2].chooseSource(source, period: "week")
    precondition(!home.slots[2].authorized && !permit(2, "query-ranking"))
    home.setEnabled(false, for: home.slots[0].id)
    precondition(!permit(0, "refresh") && !permit(0, "open-details"))
    print("Home source: explicit consent, script, period, instance, refresh, stale actions and online picks passed.")

    let detail: BrowseDetail = try shelf.perform(SourceRequest(op: "detail", key: source, id: book.id))
    precondition(detail.author == "林舟" && detail.book.tags.contains("冒险"))
    precondition(detail.tagTarget == true && detail.tagNamespaces?["冒险"] == "题材")
    let entries = detail.displayTags
    precondition(entries.map(\.label) == ["冒险", "题材 · 海洋", "风格 · 海洋"])
    var oldDetail = detail
    oldDetail.tagEntries = nil
    precondition(oldDetail.displayTags.map(\.label) == detail.book.tags)
    precondition(oldDetail.displayTags[1].namespace == "题材")
    let tag: BrowseTagTarget = try shelf.perform(detail.target(for: entries[0]))
    precondition(tag.kind == .category && tag.channel == category.id && tag.options == ["reverse"])
    let taggedBooks: BrowsePage = try shelf.perform(SourceRequest(op: "feed", key: source,
        kind: tag.kind.rawValue, keyword: tag.keyword, channel: tag.channel, options: tag.options))
    precondition(taggedBooks.comics.first?.title == "风向")
    let groupedTag: BrowseTagTarget = try shelf.perform(detail.target(for: entries[2]))
    precondition(groupedTag.kind == .category && groupedTag.keyword == "海洋")
    let plainTag: BrowseTagTarget = try shelf.perform(detail.target(for: entries[1]))
    precondition(plainTag.kind == .search && plainTag.keyword == "海洋")
    precondition(detail.groups == ["上卷", "下卷"] && detail.rating == "4.5")
    precondition(detail.comments.count == 1 && detail.related.first?.title == "风向" && detail.thumbnails.count == 2)
    var seen = Set<Data>()
    for episode in detail.chapters {
        let chapter: BrowsePages = try shelf.perform(
            SourceRequest(op: "pages", key: source, id: book.id, chapter: .id(episode.id), group: episode.group))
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

private func checkMixedHome(_ shelf: SourceClient, state: SourceState, primary: BrowseBook, second: BrowseBook,
                            channel: String, read: BrowsePreferences, download: SavedDownload) throws {
    var slot = LocalModule(.sourceDaily)
    slot.chooseSource(primary.key, period: nil)
    slot.chooseChannel(channel)
    let revisions = [primary.key: 1, second.key: 3]
    func authorize() -> HomeSourceFeed {
        let selected = HomeSourceSelection(slot: slot, state: state)!
        selected.approve(&slot)
        return HomeSourceFeed(slot: slot, state: state, revisions: revisions, day: 20_000)!
    }
    let original = authorize()
    precondition(!slot.mixed)
    slot.includeSource(second.key, enabled: true)
    precondition(slot.mixed && !slot.authorized && !LocalLayout([slot]).permits("open-details", for: original.slot))
    let discover = authorize()
    let discovery = try discover.daily(lane: "home-both", batch: 0)
    precondition(discovery.origins.map(\.channel) == [channel, ""])
    let firstPage = try shelf.perform(discovery)
    precondition(firstPage.comics.map(\.identity) == [primary.identity])
    slot.tagInput = " 冒险，冒险,  "
    precondition(slot.tags == ["冒险"] && !slot.authorized)
    let category = try authorize().daily(lane: "home-tags", batch: 0)
    precondition(category.origins.allSatisfy { $0.channel.isEmpty })
    let byCategory = try shelf.perform(category)
    precondition(byCategory.comics.map(\.identity) == [primary.identity])
    slot.tagInput = "风"
    let both = authorize()
    let request = try both.daily(lane: "home-tags", batch: 1, language: "zh")
    precondition(request.batch == 1 && request.language == "zh" && request.seed == 0)
    let page = try shelf.perform(request)
    let identities = Set(page.comics.map(\.identity))
    precondition(identities == [primary.identity, second.identity] && both.revision(for: second.key) == 3)
    func cards(_ blocked: String = "", _ history: BrowsePreferences = BrowsePreferences(),
               _ downloads: [SavedDownload] = []) -> Set<BrowseIdentity> {
        Set(both.select(page.comics, blocked: blocked, progress: history, downloads: downloads, batch: 1).rows.map(\.id))
    }
    precondition(cards() == identities && cards("风眼") == [second.identity])
    precondition(cards("", read) == [second.identity] && cards("", BrowsePreferences(), [download]) == [second.identity])
    // Simulate a second candidate becoming available between batches. Even
    // when rotation would repeat the first candidate, prefer the unseen one.
    var compact = slot
    compact.limit = 1
    let narrow = HomeSourceFeed(slot: compact, state: state, revisions: revisions, day: 20_000)!
    func next(_ pool: [BrowseBook], _ previous: [BrowseIdentity] = []) -> HomeSourceFeed.Row {
        narrow.select(pool, blocked: "", progress: BrowsePreferences(), downloads: [],
                      batch: 1, previous: previous).rows[0]
    }
    let repeatCandidate = next(page.comics)
    precondition(next(page.comics, [repeatCandidate.id]).id != repeatCandidate.id)
    precondition(next([repeatCandidate.book], [repeatCandidate.id]).id == repeatCandidate.id)
    let alien = BrowseBook(key: "not-allowed", id: primary.id, title: "", subtitle: "", cover: "", tags: [], details: true)
    precondition(!request.accepts(BrowsePage(comics: [alien], more: false, cursor: "")))
    let restored = try JSONDecoder().decode(LocalModule.self, from: JSONEncoder().encode(slot))
    precondition(restored == slot && HomeSourceSelection(slot: restored, state: state)?.approved(by: restored) == true)
    var layout = LocalLayout([slot])
    layout.duplicate(slot.id)
    precondition(layout.slots[1].sourceKeys == slot.sourceKeys && layout.slots[1].tags == ["风"] && !layout.slots[1].authorized)
    func permits(_ live: SourceState, _ versions: [String: Int]) -> Bool {
        both.permits("open-details", layout: layout, editing: false, state: live, revisions: versions, day: 20_000)
    }
    precondition(permits(state, revisions))
    precondition(!permits(state, [primary.key: 1, second.key: 4]))
    var changed = state.items
    changed[changed.firstIndex(where: { $0.key == second.key })!].scriptDigest = String(repeating: "0", count: 64)
    let replaced = SourceState(external: state.external, persistent: state.persistent, selected: state.selected, items: changed)
    precondition(!permits(replaced, revisions))
    let disabled: SourceState = try shelf.perform(SourceRequest(op: "enable", key: second.key, value: false))
    precondition(!permits(disabled, revisions) && HomeSourceSelection(slot: slot, state: disabled) == nil)
    do {
        _ = try shelf.perform(request)
        preconditionFailure("A disabled source must stop mixed requests")
    } catch let failure as SourceFailure { precondition(failure.code == "disabled") }
    let _: SourceState = try shelf.perform(SourceRequest(op: "enable", key: second.key, value: true))
    slot.tagInput = "error"
    let partial = try shelf.perform(authorize().daily(lane: "home-error", batch: 0))
    precondition(partial.comics.map(\.identity) == [second.identity])
    slot.includeSource(second.key, enabled: false)
    precondition(!slot.authorized && slot.mixed)
    slot.tagInput = "风"
    let only = try shelf.perform(authorize().daily(lane: "home-one", batch: 0))
    precondition(only.comics.map(\.identity) == [primary.identity])
    slot.tagInput = (0...32).map(String.init).joined(separator: ",")
    precondition(!slot.validTags && HomeSourceSelection(slot: slot, state: state) == nil)
    slot.tagInput = String(repeating: "风", count: 1400)
    precondition(!slot.validTags)
    slot.tagInput = ""
    precondition(!slot.mixed && !slot.authorized)
    for number in 0..<70 { slot.includeSource("other-\(number)", enabled: true) }
    precondition(slot.sourceKeys.count == 64)
    print("Mixed Home: Discover, tags, two source IDs, live grants, downloads, history and limits passed.")
}

let saved = directory.appendingPathComponent("collection")
let cloud = "f5_a"
do {
    let shelf = try SourceClient(directory: saved, external: true, vaultKey: key)
    let preview: SourcePreview = try shelf.perform(SourceRequest.read(fixtures.appendingPathComponent("browse.js")))
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    let detail: BrowseDetail = try shelf.perform(SourceRequest(op: "detail", key: cloud, id: "007"))
    let book = detail.book
    let chapter = detail.chapters[1]
    let _: SavedLibrary = try shelf.perform(SourceRequest(op: "folder", folder: "航海"))
    let _: SavedLibrary = try shelf.perform(SourceRequest(op: "favorite", book: book, chapters: detail.chapters, folder: "航海"))
    let local = BrowseBook(key: "@local", id: "007", title: "本地漫画", subtitle: "", cover: "", tags: [], details: false)
    let _: SavedLibrary = try shelf.perform(SourceRequest(op: "favorite", book: local, chapters: [], folder: "航海"))
    for (order, first) in [("first", cloud), ("last", "@local"), ("keep", "@local")] {
        let _: SavedLibrary = try shelf.perform(SourceRequest(op: "order", order: order))
        let updated: SavedLibrary = try shelf.perform(SourceRequest(op: "read", key: cloud, id: book.id))
        precondition(updated.inFolder("航海").map { $0.book.key }.first == first)
    }
    let checks: SavedLibrary = try shelf.perform(SourceRequest(op: "checkUpdates"))
    precondition(checks.failures == 0 && checks.favorites.count == 2)
    precondition(detail.remote == true)
    let folders: RemoteFolders = try shelf.perform(SourceRequest(op: "remoteFolders", key: cloud, id: book.id))
    precondition(folders.folders.contains { $0.id == "later" })
    let result: RemoteSaved = try shelf.perform(SourceRequest(op: "remoteFavorite", key: cloud, id: book.id, folder: "later", enabled: true))
    precondition(result.saved)
    let list: BrowsePage = try shelf.perform(SourceRequest(op: "remoteList", key: cloud, page: 1, folder: "later"))
    precondition(list.comics.contains { $0.identity == book.identity })
    precondition(detail.archives == true)
    let archives: ArchiveChoices = try shelf.perform(SourceRequest(op: "archives", key: cloud, id: book.id))
    precondition(archives.items.map(\.id) == ["007"])
    let archive: SavedLibrary = try shelf.perform(archives.enqueue(archives.items[0], book: book))
    let package = archive.pending[0]
    precondition(package.archive == true && package.bytes == 0 && archive.offline(book) == nil)
    let stopped: SavedLibrary = try shelf.perform(package.command("pause"))
    precondition(stopped.queuedJobs == [] && stopped.pending.isEmpty)
    let _: SavedLibrary = try shelf.perform(package.command("cancelDownload"))
    let started: SavedLibrary = try shelf.perform(SourceRequest(op: "enqueue", book: book, chapters: [chapter]))
    let id = started.downloads[0].job
    let part: SavedLibrary = try shelf.perform(SourceRequest(op: "step", job: id))
    precondition(part.downloads[0].done == 1 && part.offline(book, chapter: chapter) == nil)
    let paused: SavedLibrary = try shelf.perform(SourceRequest(op: "pause", job: id))
    precondition(paused.downloads[0].status == "paused")
}
do {
    let shelf = try SourceClient(directory: saved, external: true, vaultKey: key)
    let paused: SavedLibrary = try shelf.perform(SourceRequest(op: "library"))
    precondition(paused.downloads[0].status == "paused" && paused.downloads[0].done == 1)
    let id = paused.downloads[0].job
    let _: SavedLibrary = try shelf.perform(SourceRequest(op: "resume", job: id))
    let complete: SavedLibrary = try shelf.perform(SourceRequest(op: "step", job: id))
    precondition(complete.downloads[0].complete && complete.downloads[0].done == 2)
    let _: SourceState = try shelf.perform(SourceRequest(op: "enable", key: cloud, value: false))
    let _: SavedLibrary = try shelf.perform(SourceRequest(op: "clearCache"))
}
do {
    let shelf = try SourceClient(directory: saved, external: true, vaultKey: key)
    let detail: BrowseDetail = try shelf.perform(SourceRequest(op: "offlineDetail", key: cloud, id: "007"))
    precondition(detail.chapters.count == 1 && detail.chapters[0].group == "下卷")
    let chapter = detail.chapters[0]
    let pages: BrowsePages = try shelf.perform(SourceRequest(op: "offlinePages", key: cloud, id: "007",
                                                            chapter: .id(chapter.id), group: chapter.group))
    precondition(pages.images.count == 2 && pages.images[1].hasPrefix("offline:"))
    let image: BrowseImage = try shelf.perform(SourceRequest(op: "image", key: cloud, url: pages.images[1]))
    precondition(Data(base64Encoded: image.bytes)?.starts(with: [137, 80, 78, 71]) == true)
    let marked: SavedLibrary = try shelf.perform(SourceRequest(op: "picture", url: pages.images[1], page: 1,
                                                             chapter: .info(chapter), book: detail.book))
    let mark = marked.pictures[0]
    precondition(mark.chapter == chapter && mark.page == 1 && mark.book.identity == detail.book.identity)
    let deleted: SavedLibrary = try shelf.perform(SourceRequest(op: "cancelDownload", job: marked.downloads[0].job))
    precondition(deleted.downloads.isEmpty)
    let standalone: BrowseImage = try shelf.perform(SourceRequest(op: "image", key: cloud, url: mark.cover))
    precondition(standalone.bytes == image.bytes)
    let unmarked: SavedLibrary = try shelf.perform(mark.removal)
    precondition(unmarked.pictures.isEmpty)
}
print("Collections: local and online order, remote folder, partial restart, offline chapter and persistent picture passed.")

do {
    let shelf = try SourceClient(directory: directory.appendingPathComponent("exchange"), external: true, vaultKey: key)
    let preview: SourcePreview = try shelf.perform(SourceRequest.read(fixtures.appendingPathComponent("browse.js")))
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    let member = SourceRequest(op: "remoteFavorite", key: cloud, id: "007", folder: "later", enabled: true)
    let _: RemoteSaved = try shelf.perform(member)
    let _: RemoteSaved = try shelf.perform(SourceRequest(op: "remoteFavorite", key: cloud, id: "卷/二",
                                                        folder: "later", enabled: true))
    let first: SavedLibrary = try shelf.perform(SourceRequest(op: "syncFolder", key: cloud, folder: "later",
                                                            name: "远行", limit: 1))
    precondition(first.added == 1)
    let remainder: SavedLibrary = try shelf.perform(SourceRequest(op: "syncFolder", key: cloud, folder: "later", name: "远行"))
    precondition(remainder.added == 1 && remainder.inFolder("远行").count == 2)
    try expect("conflict", SourceRequest(op: "syncFolder", key: cloud, folder: "main", name: "远行"), on: shelf)
    let items = remainder.inFolder("远行").map { SavedBookID($0.book.identity) }
    let copy: SavedLibrary = try shelf.perform(SourceRequest(op: "transfer", folder: "默认收藏", copy: true,
                                                           from: "远行", books: items))
    precondition(copy.favorites.count == 4 && copy.inFolder("").count == 2)
    let moved: SavedLibrary = try shelf.perform(SourceRequest(op: "transfer", folder: "默认收藏", copy: false,
                                                            from: "远行", books: items))
    precondition(moved.favorites.count == 2)
    let folder: ExportedFolder = try shelf.perform(SourceRequest(op: "exportFolder", folder: "默认收藏"))
    let restored: SavedLibrary = try shelf.perform(SourceRequest(op: "importFolder", content: folder.content))
    precondition(restored.imported != nil && restored.imported != "默认收藏")
    precondition(restored.inFolder(restored.imported!).allSatisfy { !$0.following })
    let ordered: SavedLibrary = try shelf.perform(SourceRequest(op: "insert", value: .position("first")))
    precondition(ordered.insert == "first")
    let checked: SavedLibrary = try shelf.perform(SourceRequest(op: "checkUpdates", folder: "远行"))
    let read: SavedLibrary = try shelf.perform(SourceRequest(op: "markRead", folder: "默认收藏"))
    precondition(checked.favorites.map { $0.book.identity } == read.favorites.map { $0.book.identity })
}
print("Collection actions: capped sync, conflict, multiselect transfer, JSON round trip, insertion and marking read passed.")

do {
    let source = try SourceClient(directory: directory.appendingPathComponent("backupFrom"), external: true, vaultKey: key)
    let receiver = try SourceClient(directory: directory.appendingPathComponent("backupTo"), external: true, vaultKey: key)
    let unavailable: NetworkPolicy = try receiver.perform(SourceRequest(op: "networkOptions", offline: true, timeout: 5))
    precondition(unavailable.offline && unavailable.timeout == 5)
    let local = BrowseBook(key: "@local", id: "分卷.cbz", title: "本地漫画", subtitle: "", cover: "", tags: [], details: false)
    let _: SavedLibrary = try source.perform(SourceRequest(op: "favorite", book: local, chapters: [], folder: "默认收藏"))
    let preview: SourcePreview = try source.perform(SourceRequest.read(fixtures.appendingPathComponent("browse.js")))
    let _: SourceState = try source.perform(SourceRequest(op: "commit", ticket: preview.ticket))
    let detail: BrowseDetail = try source.perform(SourceRequest(op: "detail", key: cloud, id: "007"))
    let _: SavedLibrary = try source.perform(SourceRequest(op: "enqueue", book: detail.book, chapters: [detail.chapters[1]]))
    let point = LocalPosition(id: local.id, page: 3, total: 4, pageKey: "卷二/第10话/1.png", mode: "rtl")
    let mark = OnlinePosition(book: String(repeating: "a", count: 64), chapter: String(repeating: "1", count: 64), page: 2)
    let data = BackupHost(local: [point], pictures: [point], online: [mark], preferences: ReaderPreferences().portable)
    let saved: BackupText = try source.perform(SourceRequest(op: "backupExport", host: data, exclude: []))
    let noHistory: BackupPreview = try receiver.perform(
        SourceRequest(op: "backupInspect", content: saved.content, exclude: ["history", "preferences", "pictures"]))
    precondition(noHistory.omitsData)
    precondition(noHistory.host.local == nil && noHistory.host.online == nil && noHistory.host.pictures == nil)
    precondition(noHistory.host.preferences == nil && noHistory.localFavorites == [local.id])
    let inspect = SourceRequest(op: "backupInspect", content: saved.content)
    let plan: BackupPreview = try receiver.perform(inspect)
    precondition(!plan.omitsData && plan.skipped == 0)
    for section in ["history", "favorites", "pictures", "downloads", "preferences"] {
        let filtered: BackupPreview = try receiver.perform(
            SourceRequest(op: "backupInspect", content: saved.content, exclude: [section]))
        precondition(filtered.omitsData && (filtered.skipped ?? 0) > 0)
    }
    precondition(plan.host.local == [point] && plan.host.online == [mark] && plan.host.pictures == [point])
    let _: SavedLibrary = try receiver.perform(SourceRequest(op: "folder", folder: "已修改"))
    try expect("conflict", SourceRequest(op: "backupApply", content: saved.content, revision: plan.revision), on: receiver)
    let fresh: BackupPreview = try receiver.perform(inspect)
    let restored: SavedLibrary = try receiver.perform(SourceRequest(op: "backupApply", content: saved.content,
                                                     localMap: [local.id: "改名.cbz"], revision: fresh.revision))
    precondition(restored.favorites.first?.book.id == "改名.cbz" && restored.folders.contains("已修改"))
    precondition(restored.downloads.count == 1 && restored.downloads.first?.status == "paused")
    let registry: SourceState = try receiver.perform(SourceRequest(op: "state"))
    precondition(registry.items.isEmpty)
}
print("Backups: isolated profiles, file mapping, exclusions, revision guard and paused plans without source grants passed.")

do {
    let file = fixtures.appendingPathComponent("../../library/v1/reading.json").standardizedFileURL
    let content = try String(contentsOf: file, encoding: .utf8)
    let shelf = try SourceClient(directory: directory.appendingPathComponent("common"), external: true, vaultKey: key)
    let info: BackupPreview = try shelf.perform(SourceRequest(op: "backupInspect", content: content))
    precondition(info.host.local?.first?.page == 4 && info.host.local?.first?.pageKey == "卷二/第10话/10.png")
    let restored: SavedLibrary = try shelf.perform(SourceRequest(op: "backupApply", content: content,
                                                   localMap: ["chapters.cbz": "已改名.cbz"], revision: info.revision))
    precondition(restored.favorites.contains { $0.book.id == "已改名.cbz" && $0.book.local })
    precondition(restored.downloads.first?.status == "paused")
    let pending: SourcePreview = try shelf.perform(SourceRequest.read(fixtures.appendingPathComponent("browse.js")))
    let _: SourceState = try shelf.perform(SourceRequest(op: "commit", ticket: pending.ticket))
    let detail: BrowseDetail = try shelf.perform(SourceRequest(op: "detail", key: "f5_a", id: "007"))
    var history = BrowsePreferences()
    history.merge(positions: info.host.online ?? [])
    let matched = history.last(in: detail)
    precondition(matched?.index == 1 && matched?.page == 1)

    let legacy: [String: Any] = ["format": "revenera.portable", "version": 1, "host": ["online": [[
        "book": detail.book.identity.preferenceID, "chapter": readerIdentity(first: "", second: "e/2"),
        "page": 2, "total": 2, "android": ["key": "f5_a", "id": "007", "title": "风眼",
            "eid": "e/2", "ep": 2, "group": 2, "read": "1,2"]
    ]]]]
    let payload = String(decoding: try JSONSerialization.data(withJSONObject: legacy), as: UTF8.self)
    let old: BackupPreview = try shelf.perform(SourceRequest(op: "backupInspect", content: payload))
    precondition(old.androidOnly == 1 && old.omitsData && old.summary.online == 1)
    var fromAndroid = BrowsePreferences()
    fromAndroid.merge(positions: old.host.online!)
    let reopened = BrowsePreferences(saved: fromAndroid.encoded)
    precondition(reopened.recent().first?.book?.identity == detail.book.identity)
    precondition(reopened.last(in: detail)?.page == 1 && reopened.last(in: detail, fullCatalog: false) == nil)
}
print("Shared migration fixture: fourth grouped local page, mapped favorite and paused remote plan passed.")

let multiDirectory = directory.appendingPathComponent("grouped")
let multiProgress = directory.appendingPathComponent("history.json")
let multiFile = fixtures.appendingPathComponent("../../library/v1/multi-chapter.json").standardizedFileURL
let importText = try String(contentsOf: multiFile, encoding: .utf8)
do {
    let client = try SourceClient(directory: multiDirectory, external: true, vaultKey: key)
    let preview: BackupPreview = try client.perform(SourceRequest(op: "backupInspect", content: importText))
    precondition(preview.summary.online == 2 && preview.skipped == 0 && !preview.omitsData)
    let _: SavedLibrary = try client.perform(SourceRequest(op: "backupApply", content: importText,
                                                            localMap: [:], revision: preview.revision))
    var history = BrowsePreferences()
    history.merge(positions: preview.host.online!, order: 10)
    try history.encoded!.write(to: multiProgress, options: .atomic)
}
do {
    let client = try SourceClient(directory: multiDirectory, external: true, vaultKey: key)
    var history = BrowsePreferences(saved: try Data(contentsOf: multiProgress))
    let local = ReaderEntry(book: "local", chapter: "", order: 10)
    let unresolved = history.recent(local: [local])
    precondition(unresolved.count == 2 && unresolved[0].local == 0 && unresolved[1].book == nil)
    let exported: BackupText = try client.perform(SourceRequest(op: "backupExport",
                                                               host: BackupHost(online: history.positions), exclude: []))
    let checked: BackupPreview = try client.perform(SourceRequest(op: "backupInspect", content: exported.content))
    precondition(checked.summary.online == 2 && checked.skipped == 0 && checked.host.online == history.positions)
    precondition(history.positions.map(\.page) == [2, 1] && history.positions.map(\.total) == [2, 2])
    let script = try String(contentsOf: fixtures.appendingPathComponent("browse.js"), encoding: .utf8)
        .replacingOccurrences(of: "'01': '启程'", with: "'e/2': '启程'")
    let pending: SourcePreview = try client.perform(SourceRequest(op: "prepare", script: script))
    let _: SourceState = try client.perform(SourceRequest(op: "commit", ticket: pending.ticket))
    let detail: BrowseDetail = try client.perform(SourceRequest(op: "detail", key: cloud, id: "007"))
    let upper = detail.chapters[0], lower = detail.chapters[1]
    precondition(upper.id == lower.id && upper.group != lower.group)
    history.link(detail.book)
    precondition(history.recent().first?.book?.identity == detail.book.identity)
    precondition(history.chapterPages(in: detail) == [0, 1])
    precondition(history.last(in: detail)?.index == 1 && history.last(in: detail)?.page == 1)
    let reversed = BrowseDetail(book: detail.book, author: "", description: "", rating: "",
                                chapters: [lower, upper], related: [], thumbnails: [], comments: [])
    precondition(history.last(in: reversed)?.index == 0 && history.chapterPages(in: reversed) == [1, 0])
    let partial = BrowseDetail(book: detail.book, author: "", description: "", rating: "",
                               chapters: [upper], related: [], thumbnails: [], comments: [])
    precondition(history.target(in: partial, fullCatalog: false).kind == .missing)
    precondition(history.target(in: partial, fullCatalog: false, selected: 0).page == 0)
    var saved: SavedLibrary = try client.perform(SourceRequest(op: "enqueue", book: detail.book, chapters: detail.chapters))
    precondition(saved.downloads.count == 2)
    for job in saved.downloads {
        for _ in 0..<2 {
            saved = try client.perform(SourceRequest(op: "step", job: job.job))
        }
    }
    precondition(saved.downloads.allSatisfy(\.complete))
    let _: SourceState = try client.perform(SourceRequest(op: "remove", key: cloud))
    let second = BrowseIdentity(source: "f5_b", comic: "007")
    history.record(second, chapter: upper, page: 0, total: 2, title: "另一部")
    history.record(detail.book.identity, chapter: upper, page: 0, total: 2, title: detail.book.title)
    let timeline = history.recent(local: [local], saved: saved)
    precondition(timeline.count == 3 && timeline[0].book?.identity == detail.book.identity && timeline[0].offline)
    precondition(timeline[1].book?.identity == second && !timeline[1].offline && timeline[2].local == 0)
    history.privateReading = true
    try history.encoded!.write(to: multiProgress, options: .atomic)
}
do {
    let client = try SourceClient(directory: multiDirectory, external: true, vaultKey: key)
    var history = BrowsePreferences(saved: try Data(contentsOf: multiProgress))
    let saved: SavedLibrary = try client.perform(SourceRequest(op: "library"))
    let offline: BrowseDetail = try client.perform(SourceRequest(op: "offlineDetail", key: cloud, id: "007"))
    precondition(history.privateReading && offline.chapters.count == 2 && history.recent(saved: saved)[0].offline)
    let before = history.positions
    for (index, chapter) in offline.chapters.enumerated() {
        let point = history.target(in: offline, fullCatalog: false, selected: index)
        precondition(point.kind == .manual && point.page == (chapter.group == "下卷" ? 1 : 0))
        let pages: BrowsePages = try client.perform(SourceRequest(op: "offlinePages", key: cloud, id: "007",
                                                                 chapter: .id(chapter.id), group: chapter.group))
        let image: BrowseImage = try client.perform(SourceRequest(op: "image", key: cloud, url: pages.images[Int(point.page)]))
        precondition(Data(base64Encoded: image.bytes)?.starts(with: [137, 80, 78, 71]) == true)
        history.record(offline.book.identity, chapter: chapter, page: 0)
    }
    precondition(history.positions == before && history.recent()[0].book?.identity == offline.book.identity)
    history.clear([offline.book.identity.preferenceID])
    let reopened = BrowsePreferences(saved: history.encoded)
    precondition(reopened.positions.count == 1 && reopened.recent()[0].book?.key == "f5_b")
    precondition(reopened.target(in: offline, fullCatalog: false).kind == .unread)
    var large = reopened
    let batch = (0..<2048).map { index in
        OnlinePosition(book: offline.book.identity.preferenceID, chapter: readerIdentity(first: "", second: String(index)),
                       page: 1, total: 2)
    }
    large.merge(positions: batch)
    precondition(BrowsePreferences(saved: large.encoded).positions.count == 2049)
    try expect("limit", SourceRequest(op: "backupExport", host: BackupHost(online: large.positions), exclude: []), on: client)
}
print("Two chapters: preview, apply, reopen, export, matching, offline reads, private visits and deletion passed.")
