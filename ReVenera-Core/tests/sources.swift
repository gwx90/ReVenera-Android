import Foundation
import ReVeneraCore

// Consume only the public Swift interface, including cancellation from another thread.
let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let script = try String(contentsOf: directory.appendingPathComponent("source.js"), encoding: .utf8)
let bytes = try Data(contentsOf: directory.appendingPathComponent("cases.json"))
let suite = try JSONSerialization.jsonObject(with: bytes) as! [String: Any]
precondition(suite["version"] as? Int == 1)
let host = try SourceSession(sourceKey: suite["source"] as! String, script: script, transport: nil)
let rows = suite["cases"] as! [[String: Any]]
precondition(!rows.isEmpty)
for row in rows {
    let name = row["name"] as! String
    let data = try JSONSerialization.data(withJSONObject: row["args"]!)
    let cancel = SourceCancellation()
    if row["error"] as? String == "cancelled" {
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.1) { cancel.cancel() }
    }
    do {
        let text = try host.call(operation: row["operation"] as! String,
                                 argumentsJson: String(decoding: data, as: UTF8.self), cancel: cancel)
        let actual = try JSONSerialization.jsonObject(with: Data(text.utf8), options: .fragmentsAllowed)
        precondition((actual as! NSObject).isEqual(row["result"]), name)
    } catch let error as SourceError {
        let code: String
        switch error {
        case .Cancelled: code = "cancelled"
        case .LoginRequired: code = "login_required"
        case .SourceError: code = "source_error"
        case .InvalidArguments: code = "invalid_arguments"
        case .Unsupported: code = "unsupported"
        default: fatalError("Unexpected source error in \(name)")
        }
        precondition(code == row["error"] as? String, name)
    }
}
print("Swift: \(rows.count) source v1 cases passed")

// Exercise UniFFI in the reverse direction without contacting a real source.
final class TestTransport: SourceTransport {
    func exchange(sourceKey: String, requestJson: String, cancel: SourceCancellation) -> String {
        precondition(sourceKey == "swift" && !cancel.isCancelled())
        let request = try! JSONSerialization.jsonObject(with: Data(requestJson.utf8)) as! [String: Any]
        precondition(request["method"] as? String == "http")
        precondition(request["url"] as? String == "https://source.invalid/007")
        return #"{"status":200,"headers":{},"body":"远行"}"#
    }
}
let networkSource = """
class SwiftMock extends ComicSource {
    key = 'swift'
    name = 'Mock'
    version = '1.0.0'
    comic = {loadInfo: async id => (await Network.get("https://source.invalid/" + id)).body}
}
"""
let connected = try SourceSession(sourceKey: "swift", script: networkSource, transport: TestTransport())
let name = try connected.call(operation: "comic.loadInfo", argumentsJson: #"["007"]"#, cancel: SourceCancellation())
precondition(name == #""远行""#)
print("Swift: source-scoped transport callback passed")
