import Foundation
import ReVeneraCore

enum MacLayoutError: LocalizedError, Equatable {
    case conflict, invalid, unsupportedVersion, tooLarge

    var errorDescription: String? {
        switch self {
        case .conflict: return "首页布局已更改，请重新载入后再编辑。"
        case .invalid: return "布局文件无效。请使用本应用导出的首页布局文件。"
        case .unsupportedVersion: return "当前版本无法读取此布局，原文件已保留。"
        case .tooLarge: return "布局文件不能超过 64 KB。"
        }
    }
}

// Only placement crosses the file boundary. A file cannot set a revision or grant access.
private struct LayoutDocument: Codable {
    let schemaVersion: Int32
    let orderedIds, hiddenIds: [String]
}

struct MacLayoutDraft: Equatable {
    fileprivate(set) var revision = UUID()
    fileprivate let defaults: [String]
    private(set) var order: [String]
    private(set) var hidden = Set<String>()

    fileprivate init(defaults: [String]) {
        self.defaults = defaults
        order = defaults
    }

    mutating func move(_ id: String, by offset: Int) {
        guard let index = order.firstIndex(of: id), offset >= -index, offset < order.count - index else { return }
        order.remove(at: index)
        order.insert(id, at: index + offset)
    }

    mutating func setHidden(_ value: Bool, for id: String) {
        guard order.contains(id) else { return }
        if value { hidden.insert(id) }
        else { hidden.remove(id) }
    }

    mutating func reset() {
        order = defaults
        hidden.removeAll()
    }

    func panels(_ panels: [Panel]) -> [Panel] {
        // An incompatible host layout has one diagnostic in place of all registered slots.
        if panels.first?.error == "future-layout" { return panels }
        return visibleIDs.compactMap { id in panels.first { $0.id == id } }
    }

    var visibleIDs: [String] {
        let entries = defaults.map { LayoutEntry(id: $0, hiddenByDefault: false) }
        let config = LayoutConfig(schemaVersion: 1, orderedIds: order, hiddenIds: Array(hidden), isCustomized: true)
        guard let result = try? resolveLayout(entries: entries, config: config) else { return [] }
        return result.visibleIds
    }

    func encoded() throws -> Data {
        let document = LayoutDocument(schemaVersion: 1, orderedIds: order, hiddenIds: order.filter(hidden.contains))
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return try encoder.encode(document)
    }

    fileprivate mutating func load(_ data: Data) throws {
        guard data.count <= MacLayoutStore.maxBytes else { throw MacLayoutError.tooLarge }
        // JSONDecoder auto-detects UTF-16/32. Restrict input to UTF-8 before checking key separators.
        guard !data.contains(0), String(data: data, encoding: .utf8) != nil else { throw MacLayoutError.invalid }
        // JSONDecoder ignores extra and duplicate keys. This closed format has exactly three
        // required fields and only the registered ASCII slot IDs, which cannot contain colons.
        guard let doc = try? JSONDecoder().decode(LayoutDocument.self, from: data),
              data.filter({ $0 == UInt8(ascii: ":") }).count == 3 else { throw MacLayoutError.invalid }
        guard doc.schemaVersion == 1 else { throw MacLayoutError.unsupportedVersion }
        let ids = Set(defaults), off = Set(doc.hiddenIds)
        guard doc.orderedIds.count == ids.count, Set(doc.orderedIds) == ids,
              doc.hiddenIds.count == off.count, off.isSubset(of: ids) else { throw MacLayoutError.invalid }
        order = doc.orderedIds
        hidden = off
    }
}

/// Keep a single store on the app's main actor. Each editor copies current when it opens.
struct MacLayoutStore {
    static let maxBytes = 64 * 1024
    private(set) var current: MacLayoutDraft
    private let file: URL?
    private var saved: Data?

    init(library: HomeLibrary, file: URL? = nil) throws {
        try self.init(defaults: library.panels(for: "home").map(\.id), file: file)
    }

    init(inMemory defaults: [String]) {
        file = nil
        current = MacLayoutDraft(defaults: defaults)
    }

    init(defaults: [String], file: URL? = nil) throws {
        self.file = file
        current = MacLayoutDraft(defaults: defaults)
        try reload()
    }

    mutating func reload() throws {
        guard let file else { return }
        let data = try Self.read(file)
        guard data != saved else { return }
        var updated = MacLayoutDraft(defaults: current.defaults)
        if let data { try updated.load(data) }
        saved = data
        current = updated
    }

    func importDraft(_ data: Data) throws -> MacLayoutDraft {
        var draft = current
        try draft.load(data)
        return draft
    }

    mutating func save(_ draft: MacLayoutDraft) throws {
        guard draft.revision == current.revision else { throw MacLayoutError.conflict }
        if let file, try Self.read(file) != saved { throw MacLayoutError.conflict }
        guard draft != current else { return }
        if let file {
            let bytes = try draft.encoded()
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try bytes.write(to: file, options: .atomic)
            saved = bytes
        }
        current = draft
        current.revision = UUID()
    }

    private static func read(_ file: URL) throws -> Data? {
        do { return try readDocument(file) }
        catch CocoaError.fileReadNoSuchFile, CocoaError.fileNoSuchFile { return nil }
    }

    static func readDocument(_ file: URL) throws -> Data {
        guard file.isFileURL else { throw MacLayoutError.invalid }
        let attributes = try FileManager.default.attributesOfItem(atPath: file.path)
        guard attributes[.type] as? FileAttributeType == .typeRegular else { throw MacLayoutError.invalid }
        guard let count = attributes[.size] as? NSNumber, count.uint64Value <= UInt64(maxBytes)
        else { throw MacLayoutError.tooLarge }
        let input = try FileHandle(forReadingFrom: file)
        defer { try? input.close() }
        let data = try input.read(upToCount: maxBytes + 1) ?? Data()
        guard data.count <= maxBytes else { throw MacLayoutError.tooLarge }
        return data
    }
}
