import Foundation

let library = try HomeLibrary(directory: URL(fileURLWithPath: CommandLine.arguments[1]))
let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
defer { try? FileManager.default.removeItem(at: folder) }
let file = folder.appendingPathComponent("layout.json")
let home = try library.panels(for: "home")
let read = "local.read", first = "local.weekly_a", second = "local.weekly_b"

func rejects(_ action: () throws -> Void, as expected: MacLayoutError? = nil) {
    do {
        try action()
        fatalError("An invalid layout was accepted")
    } catch {
        if let expected { precondition(error as? MacLayoutError == expected, "\(error)") }
    }
}

// Each editor holds a copy. A save must not change another editor or silently replace its work.
var store = try MacLayoutStore(library: library, file: file)
let initial = store.current
precondition(initial.order == [read, first, second] && initial.hidden.isEmpty)
try store.save(initial)
precondition(store.current.revision == initial.revision)
var a = initial, b = initial
a.move(second, by: -2)
a.setHidden(true, for: first)
b.setHidden(true, for: second)
precondition(store.current == initial && !FileManager.default.fileExists(atPath: file.path))
try store.save(a)
precondition(store.current.revision != initial.revision && b.hidden == [second])
precondition(store.current.order == [second, read, first] && store.current.hidden == [first])
let committed = try Data(contentsOf: file)
rejects({ try store.save(b) }, as: .conflict)
let unchanged = try Data(contentsOf: file)
precondition(committed == unchanged && store.current.hidden == [first])
b = store.current
b.reset()
try store.save(b)
precondition(store.current.order == initial.order && store.current.hidden.isEmpty)
rejects({ try store.save(a) }, as: .conflict) // still stale after returning to the original values

let imported = try store.importDraft(committed)
precondition(imported.order == a.order && imported.hidden == a.hidden && store.current.hidden.isEmpty)
try store.save(imported)
let reopened = try MacLayoutStore(library: library, file: file)
let saved = try reopened.current.encoded()
precondition(saved == committed && reopened.current.panels(home).map(\.id) == [second, read])

// Local layout cannot re-enable a missing, hidden or ungranted instance.
let missing = try library.panels(for: "hide-one")
precondition(initial.panels(missing).map(\.id) == [read, second])
let denied = try library.panels(for: "denied")
let blocked = initial.panels(denied).filter { $0.error == "denied" }
precondition(blocked.count == 2 && blocked.allSatisfy { $0.items.isEmpty && $0.commands.isEmpty })
var empty = initial
for id in empty.order { empty.setHidden(true, for: id) }
precondition(empty.panels(home).isEmpty)
let future = try library.panels(for: "future-layout")
precondition(empty.panels(future).first?.error == "future-layout")
empty.reset()
empty.move(read, by: -1)
empty.move(second, by: .max)
empty.setHidden(true, for: "unknown.id")
precondition(empty == initial)

// Exercise every visibility mask on the reordered shelf against all bundled scenarios.
var masks = 0
for scenario in library.scenarios {
    let panels = try library.panels(for: scenario.id)
    for mask in 0..<(1 << initial.order.count) {
        var draft = initial
        draft.move(second, by: -2)
        for (index, id) in initial.order.enumerated() {
            draft.setHidden(mask & (1 << index) != 0, for: id)
        }
        let actual = draft.panels(panels)
        let available = Set(panels.map(\.id)).subtracting(draft.hidden)
        let expected = scenario.id == "future-layout" ? ["host"] : [second, read, first].filter(available.contains)
        precondition(actual.map(\.id) == expected)
        masks += 1
    }
}

// A document describes the exact set of known slots. It cannot carry data or permission grants.
let json = #"{"schemaVersion":1,"orderedIds":["local.read","local.weekly_a","local.weekly_b"],"hiddenIds":[]}"#
let valid = try store.importDraft(Data(json.utf8))
precondition(valid.order == initial.order && valid.hidden.isEmpty)
for encoding in [String.Encoding.utf16LittleEndian, .utf16BigEndian, .utf32] {
    rejects { _ = try store.importDraft(json.data(using: encoding)!) }
}
for (old, new) in [
    ("1", "2"), ("1", "true"), ("1", "1.5"),
    ("local.read", "local.weekly_b"), ("local.read", "extra.slot"),
    (#""local.read","#, ""), ("[]", #"["extra.slot"]"#),
    ("[]", #"["local.read","local.read"]"#),
    ("}", #","grants":[]}"#), ("}", #","sourceKey":"source_b"}"#),
    ("}", #","schemaVersion":2}"#), ("}", #","hiddenIds":[]}"#), ("}", "")
] {
    let data = Data(json.replacingOccurrences(of: old, with: new).utf8)
    rejects { _ = try store.importDraft(data) }
}
rejects { _ = try store.importDraft(Data(repeating: 0, count: MacLayoutStore.maxBytes + 1)) }
let afterInvalidImports = try Data(contentsOf: file)
precondition(afterInvalidImports == committed && store.current.hidden == [first])

// User-selected files have the same byte limit as the app's private layout.
let other = folder.appendingPathComponent("selection.json")
try committed.write(to: other)
let copied = try MacLayoutStore.readDocument(other)
precondition(copied == committed)
rejects { _ = try MacLayoutStore.readDocument(folder) }
let link = folder.appendingPathComponent("linked.json")
try FileManager.default.createSymbolicLink(at: link, withDestinationURL: other)
rejects { _ = try MacLayoutStore.readDocument(link) }
try Data(repeating: 0, count: MacLayoutStore.maxBytes + 1).write(to: other)
rejects({ _ = try MacLayoutStore.readDocument(other) }, as: .tooLarge)

// A changed or unreadable backing file cannot be overwritten, nor can a failed save publish new state.
let unsupported = Data(json.replacingOccurrences(of: "1", with: "2").utf8)
try unsupported.write(to: file, options: .atomic)
rejects { _ = try MacLayoutStore(library: library, file: file) }
let beforeFailure = store.current
var edit = beforeFailure
edit.reset()
rejects { try store.save(edit) }
rejects({ try store.reload() }, as: .unsupportedVersion)
let afterFailure = try Data(contentsOf: file)
precondition(afterFailure == unsupported && beforeFailure == store.current)
try Data(json.utf8).write(to: file, options: .atomic)
rejects({ try store.save(edit) }, as: .conflict)
try store.reload()
precondition(store.current.order == initial.order && store.current.hidden.isEmpty)
rejects({ try store.save(edit) }, as: .conflict)
let loaded = store.current
try store.reload()
precondition(store.current == loaded)
try FileManager.default.removeItem(at: file)
try store.reload()
precondition(store.current.order == initial.order && store.current.revision != loaded.revision)
print("Mac layout: concurrent edits, reset, restart, \(masks) scenario layouts and restricted JSON passed")

// A sample import must never overwrite the personal layout, even with a matching schema.
let personal = folder.appendingPathComponent("personal.json")
var local = try MacLayoutStore(defaults: ["local.shortcuts", "local.recent"], file: personal)
rejects({ _ = try local.importDraft(initial.encoded()) }, as: .invalid)
var fromFirst = local.current, stale = local.current
fromFirst.move("local.recent", by: -1)
try local.save(fromFirst)
precondition(local.current.visibleIDs == ["local.recent", "local.shortcuts"])
rejects({ try local.save(stale) }, as: .conflict)
var allOff = local.current
for slot in allOff.order { allOff.setHidden(true, for: slot) }
try local.save(allOff)
let restoredLocal = try MacLayoutStore(defaults: ["local.shortcuts", "local.recent"], file: personal)
precondition(restoredLocal.current.visibleIDs.isEmpty)

var custom = local.current
var slots = custom.modules
slots.add(.daily)
slots.add(.ranking)
slots.add(.ranking)
slots.slots[3].authorize(true)
slots.slots[4].collection = .history
custom.configure(slots)
try local.save(custom)
let refreshed = try MacLayoutStore(defaults: MacLayoutDraft.personalIDs, file: personal)
precondition(refreshed.current.modules == slots)
let privateBytes = try Data(contentsOf: personal)
rejects({ _ = try refreshed.importDraft(privateBytes) }, as: .invalid)
let portable = try refreshed.current.encoded()
let portableText = String(decoding: portable, as: UTF8.self)
precondition(!portableText.contains("grant") && !portableText.contains(slots.slots[3].id))
let preview = try refreshed.importDraft(portable)
precondition(preview.modules.slots[3].authorized && !preview.modules.slots[4].authorized)
var removed = preview
var remaining = preview.modules
for id in MacLayoutDraft.personalIDs { remaining.remove(id) }
removed.configure(remaining)
precondition(removed.order == MacLayoutDraft.personalIDs && removed.hidden == Set(MacLayoutDraft.personalIDs))
precondition(removed.visibleIDs == remaining.visible.map(\.id))
for _ in remaining.slots.count..<LocalLayout.maximumInstances { remaining.add(.ranking) }
removed.configure(remaining)
var full = refreshed
try full.save(removed)
rejects({ _ = try full.importDraft(portable) }, as: .invalid)
precondition(full.current.modules == remaining)
print("Mac modules: private grants persist and are excluded from placement exchange")
