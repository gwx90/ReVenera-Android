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

// The app-private file includes local collection grants. Layout exchange still
// uses only the original two IDs, and cannot change any module's permissions.
private struct StoredModules: Codable {
    let schemaVersion: Int
    let modules: LocalLayout
}

struct MacLayoutDraft: Equatable {
    private var local: LocalLayout?
    static let personalIDs = LocalLayout().slots.map(\.id)

    var modules: LocalLayout {
        if let local { return local }
        return LocalLayout(order.map {
            LocalModule($0 == "local.shortcuts" ? .shortcuts : .recent, enabled: !hidden.contains($0))
        })
    }

    mutating func configure(_ layout: LocalLayout) {
        guard defaults == Self.personalIDs, layout.valid else { return }
        // The closed v1 exchange format retains removed slots as hidden.
        let present = layout.slots.filter { defaults.contains($0.id) }
        let config = LayoutConfig(schemaVersion: 1, orderedIds: present.map(\.id),
                                  hiddenIds: present.filter { !$0.enabled }.map(\.id), isCustomized: true)
        let entries = defaults.map { LayoutEntry(id: $0, hiddenByDefault: true) }
        guard let resolved = try? resolveLayout(entries: entries, config: config), resolved.canSave else { return }
        local = layout
        order = resolved.order
        hidden = Set(resolved.hidden)
    }

    fileprivate func storedData() throws -> Data {
        guard let local else { return try encoded() }
        let data = try JSONEncoder().encode(StoredModules(schemaVersion: 2, modules: local))
        guard data.count <= MacLayoutStore.maxBytes else { throw MacLayoutError.tooLarge }
        return data
    }

    fileprivate mutating func restore(_ data: Data) throws {
        if defaults == Self.personalIDs, let state = try? JSONDecoder().decode(StoredModules.self, from: data) {
            guard state.schemaVersion == 2 else { throw MacLayoutError.unsupportedVersion }
            guard state.modules.valid else { throw MacLayoutError.invalid }
            configure(state.modules)
        } else { try load(data) }
    }

    fileprivate(set) var revision = UUID()
    fileprivate let defaults: [String]
    private(set) var order: [String]
    private(set) var hidden = Set<String>()

    fileprivate init(defaults: [String]) {
        self.defaults = defaults
        order = defaults
    }

    private var placement: LayoutConfig {
        LayoutConfig(schemaVersion: 1, orderedIds: order, hiddenIds: Array(hidden), isCustomized: true)
    }

    mutating func move(_ id: String, by offset: Int) {
        if var local {
            local.move(id, by: offset)
            configure(local)
            return
        }
        order = placement.moving(id, by: offset).orderedIds
    }

    mutating func setHidden(_ value: Bool, for id: String) {
        if var local {
            local.setEnabled(!value, for: id)
            configure(local)
            return
        }
        hidden = Set(placement.editing(value ? .hide : .show, id: id).hiddenIds)
    }

    mutating func reset() {
        local = nil
        order = defaults
        hidden.removeAll()
    }

    func panels(_ panels: [Panel]) -> [Panel] {
        // An incompatible host layout has one diagnostic in place of all registered slots.
        if panels.first?.error == "future-layout" { return panels }
        return visibleIDs.compactMap { id in panels.first { $0.id == id } }
    }

    var visibleIDs: [String] {
        if let local { return local.visible.map(\.id) }
        let entries = defaults.map { LayoutEntry(id: $0, hiddenByDefault: false) }
        guard let result = try? resolveLayout(entries: entries, config: placement) else { return [] }
        return result.visibleIds
    }

    func encoded() throws -> Data {
        guard layoutValid(config: placement, expected: defaults) else { throw MacLayoutError.invalid }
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
        let config = LayoutConfig(schemaVersion: doc.schemaVersion, orderedIds: doc.orderedIds,
                                  hiddenIds: doc.hiddenIds, isCustomized: true)
        guard layoutValid(config: config, expected: defaults) else {
            throw doc.schemaVersion == 1 ? MacLayoutError.invalid : MacLayoutError.unsupportedVersion
        }
        order = config.orderedIds
        hidden = Set(config.hiddenIds)
        if var local {
            let previous = local.slots
            var placements = order.makeIterator()
            func legacy(_ id: String) -> LocalModule {
                LocalModule(id == "local.shortcuts" ? .shortcuts : .recent, enabled: !hidden.contains(id))
            }
            local.slots = previous.map { slot in
                guard defaults.contains(slot.id), let id = placements.next() else { return slot }
                return legacy(id)
            }
            while let id = placements.next() { local.slots.append(legacy(id)) }
            guard local.valid else { throw MacLayoutError.invalid }
            configure(local)
        }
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
        if let data { try updated.restore(data) }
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
            let bytes = try draft.storedData()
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
