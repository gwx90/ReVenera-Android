import Foundation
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
let response = BrowsePage(comics: [cloud], more: true, cursor: "2:+/风")
precondition(!listing.accept(response, for: superseded))
precondition(listing.accept(response, for: current) && !listing.accept(response, for: current))
let pageTwo = listing.begin(refreshed, lane: "window")
let retryPage = listing.begin(refreshed, lane: "window")
precondition(pageTwo.request.cursor == "2:+/风" && retryPage.request.page == 2)
precondition(!listing.accept(response, for: pageTwo))
precondition(listing.accept(BrowsePage(comics: [cloud], more: false, cursor: ""), for: retryPage))
precondition(listing.books.count == 1 && !listing.more)
let reset = listing.begin(search, lane: "window")
precondition(reset.request.page == 1 && reset.request.cursor == "" && listing.books.isEmpty)
precondition(!listing.accept(BrowsePage(comics: [alternative], more: false, cursor: ""), for: reset))
let one = BrowseChapter(id: "01", title: "启程", group: "上卷")
let two = BrowseChapter(id: "01", title: "归途", group: "下卷")
var preferences = BrowsePreferences()
preferences.record(BrowseProgress(book: cloud.identity, chapter: one, page: 3))
preferences.record(BrowseProgress(book: cloud.identity, chapter: two, page: 7))
preferences.choose([cloud.key, alternative.key])
preferences.remember(" 风 ")
preferences.remember("风")
preferences.remember("https://example.invalid/private")
let saved = try JSONEncoder().encode(preferences)
precondition(!String(decoding: saved, as: UTF8.self).contains("opaque"))
var restored = try JSONDecoder().decode(BrowsePreferences.self, from: saved)
precondition(restored.searches == ["风"])
precondition(restored.active(in: [cloud.key], defaultKey: "") == [cloud.key])
precondition(restored.page(cloud.identity, chapter: one) == 3 && restored.page(cloud.identity, chapter: two) == 7)
precondition(restored.page(alternative.identity, chapter: two) == 0)
restored.forget(nil)
precondition(restored.searches.isEmpty)
print("Browse filters, stale results, cursor retries, history and grouped progress passed.")
