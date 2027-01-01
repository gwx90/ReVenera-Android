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
let request = try SourceRequest(op: "login", key: source.key, username: "a", password: "b\"c").json()
let json = try JSONSerialization.jsonObject(with: Data(request.utf8)) as! [String: String]
precondition(json == ["op": "login", "key": "a", "username": "a", "password": "b\"c"])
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
