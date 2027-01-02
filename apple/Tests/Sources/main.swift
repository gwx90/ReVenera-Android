import Foundation
import ReVeneraCore
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

let fixture = """
{"ok":true, "data":{"external":true,"persistent":false,"selected":"a","items":[
{"name":"来源","key":"a","version":"1.2","url":"","enabled":true,"granted":false,"logged":false,
"login":true,"cookies":[],"website":"https://login.example.com/in","register":"",
"ranking":["day-今日-排行","month-月榜","day-重复"],"search":true,"builtin":"",
"origins":["https://login.example.com","https://www.example.com:8443"]}]}}
"""
let state = try SourceReply<SourceState>.decode(fixture)
let source = state.current!
precondition(source.rankingProblem == SourceFailure("denied"))
precondition(source.periods.map(\.id) == ["day", "month"] && source.periods.first?.name == "今日-排行")
precondition(source.approved(URL(string: "https://LOGIN.example.com:443/a?x=1")))
precondition(source.approved(URL(string: "https://www.example.com:8443/page")))
precondition(source.allowsLoginCapture(URL(string: "https://login.example.com/profile")))
precondition(!source.allowsLoginCapture(URL(string: "https://www.example.com:8443/profile")))
precondition(WebsiteScope.validOrigin("https://www.example.com:8443/"))
precondition(!WebsiteScope.validOrigin("https://www.example.com/profile"))
precondition(!WebsiteScope.validOrigin("https://www.example.com?login=1"))
for address in ["https://login.example.com.other.org", "http://login.example.com", "https://www.example.com",
                "https://login.example.com:8443", "https://account@login.example.com", "file:///a"] {
    precondition(!source.approved(URL(string: address)))
}

func cookie(_ name: String, _ domain: String, _ path: String = "/") -> HTTPCookie {
    HTTPCookie(properties: [.name: name, .domain: domain, .value: "ok", .path: path])!
}
let cookies = [cookie("parent", ".example.com"), cookie("same", "login.example.com", "/in"),
               cookie("wrong", "example.com"), cookie("sibling", "www.example.com"),
               cookie("suffix", ".ample.com"), cookie("other", "login.example.com", "/inside")]
let header = WebsiteScope.header(for: URL(string: "https://login.example.com/in/now")!, cookies: cookies)
precondition(header == "same=ok; parent=ok")
precondition(WebsiteScope.header(for: URL(string: "http://login.example.com/")!, cookies: cookies).isEmpty)
precondition(WebsiteScope.header(for: URL(string: "https://login.example.com/insideA")!,
                                 cookies: cookies) == "parent=ok")
precondition(SourceEntry(key: "a", name: "", version: "1.10", url: "").newer(than: source))
precondition(!SourceEntry(key: "a", name: "", version: "1.1", url: "").newer(than: source))
precondition(SourceEntry.isNewer("1.0.0", than: "v1.0.0-rc"))
precondition(SourceEntry.isNewer("1.0.0-rc.11", than: "1.0.0-rc.2"))
precondition(!SourceEntry.isNewer("v1.0.0+build1", than: "1.0.0+other"))
precondition(!SourceEntry.isNewer("1.0.0-beta", than: "1.0.0"))
precondition(SourceEntry.isNewer("1.0.0.hotfix", than: "1.0.0"))
precondition(!SourceEntry.isNewer("invalid", than: "1.0.0"))
let request = try SourceRequest(op: "login", key: source.key, username: "a", password: "b\"c").json()
let json = try JSONSerialization.jsonObject(with: Data(request.utf8)) as! [String: String]
precondition(json == ["op": "login", "key": "a", "username": "a", "password": "b\"c"])
let updates = try SourceReply<SourceUpdates>.decode("""
{"ok":true,"data":{"items":[{"key":"a","name":"来源","version":"1.10","url":"https://example.com/a.js"}],
"failed":["b"]}}
""")
precondition(updates.failed.count == 1 && updates.items.first?.newer(than: source) == true)
let failures = ["no_source", "disabled", "login_required", "login_expired", "denied", "no_ranking", "offline"]
precondition(Set(failures.map { SourceFailure($0).message }).count == failures.count)
do {
    _ = try SourceReply<SourceState>.decode(#"{"ok":false,"error":"login_expired"}"#)
    fatalError("An expired login must not render a successful response")
} catch let problem as SourceFailure {
    precondition(problem.needsLogin)
}
let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
defer { try? FileManager.default.removeItem(at: file) }
for size in [1, 4 * 1024 * 1024, 4 * 1024 * 1024 + 1] {
    try Data(repeating: 0x61, count: size).write(to: file)
    let result = try? SourceRequest.read(file)
    precondition((result != nil) == (size <= 4 * 1024 * 1024))
}
try Data([0xFF]).write(to: file)
let malformed = try? SourceRequest.read(file)
precondition(malformed == nil)
print("Source requests, periods, errors, web origins, cookie scope and file limits passed.")

@MainActor
func testWindows() async throws {
    let requests = RankingRequests()
    var order = [String]()
    let day = SourceRanking(comics: [SourceComic(id: "1", title: "日榜")])
    var release: CheckedContinuation<Void, Never>?
    let first = Task {
        try await requests.load(source, period: "day") {
            order.append("day")
            await withCheckedContinuation { release = $0 }
            order.append("done")
            return day
        }
    }
    while release == nil { await Task.yield() }
    let second = Task {
        order.append("joined")
        return try await requests.load(source, period: "day") {
            fatalError("A second window should share the active ranking")
        }
    }
    while !order.contains("joined") { await Task.yield() }
    let month = Task {
        order.append("queued")
        return try await requests.load(source, period: "month") {
            order.append("month")
            return SourceRanking(comics: [])
        }
    }
    while !order.contains("queued") { await Task.yield() }
    release?.resume()
    let shared = try await second.value
    _ = try await first.value
    let next = try await month.value
    precondition(shared.comics == day.comics && next.comics.isEmpty)
    precondition(order == ["day", "joined", "queued", "done", "month"])
}

try await testWindows()
print("Concurrent windows share an active ranking and queue other periods.")

let cloud = BrowseBook(key: "source_1", id: "007", title: "风眼", subtitle: "", cover: "opaque",
                       tags: ["海洋"], details: true)
let alternative = BrowseBook(key: "source_2", id: "007", title: "另一部", subtitle: "", cover: "",
                             tags: [], details: false)
var described = cloud
described.description = "Tropical island"
precondition(BrowseBook.visible([described, alternative], blocked: [" island "]) == [alternative])
precondition(BrowseBook.visible([cloud, alternative], blocked: ["海洋"]) == [alternative])
let search = BrowseQuery(key: cloud.key, revision: 1, kind: .search, keyword: "风", options: ["forward"])
precondition(!search.supportsLanguage)
for name in ["nhentai", "ehentai"] {
    var scoped = BrowseQuery(key: name, revision: 0, kind: .search, keyword: "风")
    precondition(scoped.supportsLanguage)
    scoped.keyword = "风 language:chinese"
    precondition(!scoped.supportsLanguage)
    precondition(!BrowseQuery(key: name, revision: 0, kind: .rank).supportsLanguage)
}
var refreshed = search
refreshed.options = ["reverse"]
var listing = BrowseListing()
let superseded = listing.begin(search, lane: "window")
let current = listing.begin(refreshed, lane: "window")
let response = BrowsePage(comics: [cloud], more: true, cursor: "2:+/风", lastPage: 3)
precondition(!listing.accept(response, for: superseded))
precondition(listing.accept(response, for: current) && !listing.accept(response, for: current))
let pageTwo = listing.begin(refreshed, lane: "window")
let retryPage = listing.begin(refreshed, lane: "window")
precondition(pageTwo.request.cursor == "2:+/风" && retryPage.request.page == 2)
precondition(pageTwo.request.knownCursors == ["2:+/风"] && retryPage.request.knownCursors == pageTwo.request.knownCursors)
precondition(retryPage.request.lastPage == 3)
precondition(!listing.accept(response, for: pageTwo))
precondition(listing.accept(BrowsePage(comics: [cloud], more: false, cursor: ""), for: retryPage))
precondition(listing.books.count == 1 && !listing.more)
let reset = listing.begin(search, lane: "window")
precondition(reset.request.knownCursors == [] && reset.request.lastPage == nil)
precondition(reset.request.page == 1 && reset.request.cursor == "" && listing.books.isEmpty)
precondition(!listing.accept(BrowsePage(comics: [alternative], more: false, cursor: ""), for: reset))
let one = BrowseChapter(id: "01", title: "启程", group: "上卷")
let two = BrowseChapter(id: "01", title: "归途", group: "下卷")

// Choose one available chapter without assuming that the catalog is complete.
private extension BrowsePreferences {
    func page(_ identity: BrowseIdentity, chapter: BrowseChapter) -> Int {
        let item = BrowseBook(key: identity.source, id: identity.comic, title: "", subtitle: "",
                              cover: "", tags: [], details: true)
        let partial = BrowseDetail(book: item, author: "", description: "", rating: "",
                                   chapters: [chapter], related: [], thumbnails: [], comments: [])
        return Int(target(in: partial, fullCatalog: false, selected: 0).page)
    }
}

var preferences = BrowsePreferences()
precondition(preferences.active(in: [cloud.key, alternative.key], defaultKey: alternative.key) == [alternative.key])
preferences.record(cloud.identity, chapter: one, page: 3)
preferences.record(cloud.identity, chapter: two, page: 7)
preferences.choose([cloud.key, alternative.key])
preferences.remember(" 风 ")
preferences.remember("风")
preferences.remember("https://example.invalid/private")
let urlBook = BrowseIdentity(source: "cloud", comic: "https://example.invalid?id=token1")
let urlChapter = BrowseChapter(id: "https://example.invalid/chapter?id=token2", title: "", group: "token3")
preferences.record(urlBook, chapter: urlChapter, page: 6)
let previous = Data("""
{"searches":["风"],"targets":["source_2"],"progress":[
{"book":{"source":"cloud","comic":"https://example.invalid?id=token1"},
"chapter":"https://example.invalid/chapter?id=token2","group":"token3","page":9}]}
""".utf8)
let migrated = BrowsePreferences(saved: previous)
precondition(migrated.page(urlBook, chapter: urlChapter) == 9)
precondition(migrated.active(in: [cloud.key], defaultKey: cloud.key).isEmpty)
precondition(!String(decoding: migrated.encoded!, as: UTF8.self).contains("token"))
let saved = preferences.encoded!
let text = String(decoding: saved, as: UTF8.self)
precondition(!text.contains("opaque") && !text.contains("token") && !text.contains("example.invalid"))
var restored = BrowsePreferences(saved: saved)
precondition(restored.searches == ["风"])
precondition(restored.active(in: [cloud.key, "new"], defaultKey: "new") == [cloud.key])
precondition(restored.active(in: ["new"], defaultKey: "new").isEmpty)
precondition(restored.active(in: ["new"], defaultKey: "").isEmpty)
restored.choose([])
let deselected = BrowsePreferences(saved: restored.encoded)
precondition(deselected.active(in: [cloud.key], defaultKey: cloud.key).isEmpty)
precondition(restored.page(cloud.identity, chapter: one) == 3 && restored.page(cloud.identity, chapter: two) == 7)
precondition(restored.page(alternative.identity, chapter: two) == 0)
precondition(restored.page(urlBook, chapter: urlChapter) == 6)
let detail = BrowseDetail(book: cloud, author: "", description: "", rating: "", chapters: [one, two],
                          related: [], thumbnails: [], comments: [])
precondition(restored.last(in: detail)?.index == 1 && restored.last(in: detail)?.page == 7)
restored.record(cloud.identity, chapter: urlChapter, page: 10)
precondition(restored.last(in: detail) == nil && restored.page(cloud.identity, chapter: two) == 7)
restored.record(cloud.identity, chapter: one, page: 8)
precondition(restored.last(in: detail)?.index == 0 && restored.page(cloud.identity, chapter: one) == 8)
restored.forget(nil)
precondition(restored.searches.isEmpty)
do {
    let archive = Data(#"{"searches":[" 风 ","风","Wind","wind","https://example.invalid/token"],"progress":[]}"#.utf8)
    var recent = BrowsePreferences(saved: archive)
    precondition(recent.searches == ["风", "Wind", "wind"])
    recent.choose([alternative.key, "gone", cloud.key, alternative.key])
    precondition(recent.active(in: [cloud.key, alternative.key], defaultKey: cloud.key) == [alternative.key, cloud.key])
    for i in 1...49 { recent.remember("词\(i)") }
    recent.remember(" 词2 ")
    let restarted = BrowsePreferences(saved: recent.encoded)
    precondition(restarted.searches.count == 50 && restarted.searches.first == "词2" && restarted.searches.last == "风")
    recent.privateReading = true
    recent.remember("private term")
    precondition(BrowsePreferences(saved: recent.encoded).searches == restarted.searches)
    recent.forget("词2")
    precondition(BrowsePreferences(saved: recent.encoded).searches == Array(restarted.searches.dropFirst()))
    recent.forget(nil)
    precondition(BrowsePreferences(saved: recent.encoded).searches.isEmpty)
}
// The 2,048-row limit applies to each portable document. Importing a
// disjoint second document must not evict a previously saved chapter.
let batch = (0..<2048).map { number in
    OnlinePosition(book: cloud.identity.preferenceID, chapter: readerIdentity(first: "", second: String(number)),
                   page: 3, total: 4)
}
restored.merge(positions: batch)
let large = BrowsePreferences(saved: restored.encoded)
precondition(large.page(cloud.identity, chapter: BrowseChapter(id: "0", title: "", group: "")) == 2)
precondition(large.page(cloud.identity, chapter: one) == 8 && large.page(cloud.identity, chapter: two) == 7)
print("Browse filters, stale results, cursor retries, explicit search scope and opaque chapter progress passed.")

let sampleBook = BrowseBook(key: "coast", id: "007", title: "风眼", subtitle: "林舟", cover: "", tags: ["冒险"], details: true)
let copyBook = BrowseBook(key: "@local", id: "007", title: "另一本", subtitle: "", cover: "", tags: [], details: false)
let followed = SavedFavorite(book: sampleBook, folder: "航海", updated: true, following: true, latest: "归途")
let localStar = SavedFavorite(book: copyBook, folder: "航海", updated: false, following: false, latest: "")
let sameBook = SavedFavorite(book: sampleBook, folder: "副本", updated: true, following: true, latest: "归途")
let ready = SavedDownload(job: "a", book: sampleBook, chapter: two, status: "complete", error: "", done: 2, total: 2, bytes: 10)
let partial = SavedDownload(job: "b", book: sampleBook, chapter: one, status: "queued", error: "", done: 1, total: 2, bytes: 5)
let marks = [SavedPicture(book: sampleBook, chapter: one, page: 1, cover: "offline:mark")]
let collection = SavedLibrary(revision: 11, folders: ["航海", "副本"], order: "last",
                              favorites: [followed, localStar, sameBook], pictures: marks,
                              downloads: [partial, ready], cacheBytes: 0)
precondition(collection.inFolder("").count == 2 && collection.inFolder("副本").count == 1)
precondition(collection.updates.count == 1 && collection.containing(sampleBook) == ["航海", "副本"])
let previouslyRead = SavedFavorite(book: sampleBook, folder: "副本", updated: false, following: true, latest: "归途")
let filtered = SavedLibrary(revision: 12, folders: ["航海", "副本"], order: "last",
                            favorites: [previouslyRead, followed, localStar], pictures: [], downloads: [], cacheBytes: 0)
precondition(filtered.following(in: "").count == 1 && filtered.updates.first?.folder == "航海")
precondition(filtered.following(in: "副本").count == 1 && filtered.unread(in: "副本").isEmpty)
precondition(filtered.unread(in: "航海").map { $0.book.identity } == [sampleBook.identity])
precondition(collection.queued?.job == "b" && collection.offline(sampleBook, chapter: one) == nil)
precondition(collection.offline(sampleBook, chapter: two)?.job == "a" && collection.offline(copyBook) == nil)
precondition(collection.picture(sampleBook, chapter: one, page: 1)?.cover == "offline:mark")
precondition(collection.picture(sampleBook, chapter: two, page: 1) == nil)
let duplicates = SavedLibrary(revision: 13, folders: [], order: "last", favorites: [],
                              pictures: marks + marks, downloads: [], cacheBytes: 0)
precondition(duplicates.picture(sampleBook, chapter: one, page: 1) == nil)
precondition(sampleBook.matches("冒险", origin: "云帆") && sampleBook.matches("舟", origin: "云帆"))
precondition(!copyBook.matches("冒险", origin: "本地漫画"))
let remove = try JSONSerialization.jsonObject(with: Data(marks[0].removal.json().utf8)) as! [String: Any]
precondition((remove["chapter"] as? [String: String])?["group"] == one.group)
print("Saved library: distinct source and volume identities, search, progress, queue and picture markers passed.")
// Pre-Rust archive: SHA-256 of the UTF-8 length-prefixed pair, encoded as Foundation Data.
let priorArchive = Data(#"{"searches":[],"progress":[{"book":"uGNyAFP472xshQTHJMiknmZxWB+eucn3GBY5taJjQ7I=","chapter":"XBxnUQJDVSE7z/zIf7j0fsPOoKiTTyG8JCFkvz5H3vU=","page":1}]}"#.utf8)
let legacy = BrowsePreferences(saved: priorArchive)
precondition(legacy.page(sampleBook.identity, chapter: two) == 1)
let portable = legacy.positions
precondition(portable.count == 1 && portable[0].page == 2 && portable[0].book.count == 64)
var receiver = BrowsePreferences()
receiver.record(copyBook.identity, chapter: one, page: 3)
receiver.record(sampleBook.identity, chapter: two, page: 0)
receiver.merge(positions: portable)
let afterSync = BrowsePreferences(saved: receiver.encoded)
precondition(afterSync.page(sampleBook.identity, chapter: two) == 1)
precondition(afterSync.page(copyBook.identity, chapter: one) == 3)
precondition(afterSync.page(sampleBook.identity, chapter: one) == 0)
print("Portable progress: prior Apple archive, one-based backup and merged source/group/chapter positions passed.")

let unknownGroup = BrowseChapter(id: one.id, title: one.title, group: "")
let unambiguous = BrowseDetail(book: sampleBook, author: "", description: "", rating: "",
                               chapters: [one], related: [], thumbnails: [], comments: [])
let ambiguous = BrowseDetail(book: sampleBook, author: "", description: "", rating: "",
                             chapters: [one, two], related: [], thumbnails: [], comments: [])
var fromRoom = BrowsePreferences()
fromRoom.record(sampleBook.identity, chapter: unknownGroup, page: 9)
let android = fromRoom.positions[0]
let extensionJSON = """
{"book":"\(android.book)","chapter":"\(android.chapter)","page":10,"android":{"eid":"01"}}
"""
let extensionRecord = try JSONDecoder().decode(OnlinePosition.self, from: Data(extensionJSON.utf8))
var imported = BrowsePreferences()
imported.merge(positions: [extensionRecord])
precondition(imported.last(in: unambiguous)?.page == 9)
precondition(imported.target(in: unambiguous, selected: 0).page == 9)
precondition(imported.last(in: ambiguous) == nil && imported.last(in: unambiguous, fullCatalog: false) == nil)
precondition(imported.target(in: ambiguous, selected: 0).page == 0)
imported.record(sampleBook.identity, chapter: one, page: 2)
imported.merge(positions: [extensionRecord])
precondition(imported.last(in: unambiguous)?.page == 2)
precondition(imported.target(in: unambiguous, selected: 0).page == 2)
print("Android positions: unique chapter fallback, repeated IDs, partial offline lists and exact group priority passed.")

func expectUnmatched(_ state: BrowsePreferences, in info: BrowseDetail, fullCatalog: Bool) throws {
    do {
        _ = try state.resume(in: info, fullCatalog: fullCatalog)
        preconditionFailure("Do not replace a missing chapter with the first or another previously read chapter.")
    } catch let error as SourceFailure {
        precondition(error.code == "missing_chapter")
    }
}
var direct = BrowsePreferences()
let freshStart = try direct.resume(in: ambiguous, fullCatalog: true)
precondition(freshStart.index == 0 && freshStart.page == 0)
direct.record(sampleBook.identity, chapter: one, page: 1)
direct.record(sampleBook.identity, chapter: two, page: 8)
let lastKnown = try direct.resume(in: ambiguous, fullCatalog: false)
precondition(lastKnown.index == 1 && lastKnown.page == 8)
let originalPoints = direct.positions
try expectUnmatched(direct, in: unambiguous, fullCatalog: false)
try expectUnmatched(direct, in: unambiguous, fullCatalog: true)
precondition(direct.positions == originalPoints && direct.page(sampleBook.identity, chapter: one) == 1)
try expectUnmatched(fromRoom, in: ambiguous, fullCatalog: true)
try expectUnmatched(fromRoom, in: unambiguous, fullCatalog: false)
let foundAlias = try fromRoom.resume(in: unambiguous, fullCatalog: true)
precondition(foundAlias.page == 9)
print("Direct reading preserves unavailable and ambiguous progress, including partial downloads.")

let reordered = BrowseDetail(book: sampleBook, author: "", description: "", rating: "",
                             chapters: [two, one], related: [], thumbnails: [], comments: [])
let duplicate = BrowseDetail(book: sampleBook, author: "", description: "", rating: "",
                             chapters: [two, two], related: [], thumbnails: [], comments: [])
let repeated = BrowseDetail(book: sampleBook, author: "", description: "", rating: "",
                            chapters: [one, BrowseChapter(id: "02", title: "", group: one.group), two],
                            related: [], thumbnails: [], comments: [])
let point = direct.target(in: reordered)
precondition(point.kind == .resumed && point.index == 0 && point.page == 8)
precondition(direct.target(in: duplicate).kind == .missing)
precondition(direct.target(in: ambiguous, selected: 2).kind == .missing)
let chosen = direct.target(in: unambiguous, fullCatalog: false, selected: 0)
precondition(chosen.kind == .manual && chosen.page == 1)
precondition(BrowsePreferences().target(in: reordered).kind == .unread)
precondition(reordered.index(of: two) == 0 && duplicate.index(of: two) == nil)
precondition(unambiguous.index(of: two) == nil)
precondition(repeated.adjacent(to: 0, by: 1) == 1 && repeated.adjacent(to: 1, by: 1) == nil)
precondition(repeated.adjacent(to: 2, by: -1) == nil)
precondition(ReaderPage.step(from: 1, count: 2, by: 1, canNext: true) == 2)
precondition(ReaderPage.step(from: 1, count: 2, by: 1, canNext: true, automatic: true) == nil)
precondition(ReaderPage.step(from: 0, count: 2, by: -1, canPrevious: true) == -1)
precondition(ReaderPage.step(from: 0, count: 2, by: -1) == nil)
precondition(ReaderPage.clamped(.max, count: 4) == 3 && ReaderPage.clamped(-1, count: 4) == 0)
print("Rust reader: legacy digest, reordered catalog, explicit selection, boundary stops and ambiguous duplicates passed.")
