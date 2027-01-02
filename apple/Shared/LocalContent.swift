import Foundation
import ReVeneraCore

/// A ranking grant belongs to exactly one module and its current local collection.
struct LocalModule: Identifiable, Codable, Equatable {
    enum Kind: String, Codable, CaseIterable {
        case shortcuts, recent, daily, ranking

        var moduleID: String { "local." + rawValue }

        fileprivate var defaultOrder: Int32? {
            switch self {
            case .shortcuts: return 0
            case .recent: return 1
            case .daily, .ranking: return nil
            }
        }

        var label: String {
            switch self {
            case .shortcuts: return "快捷入口"
            case .recent: return "继续阅读"
            case .daily: return "每日推荐"
            case .ranking: return "本地阅读榜"
            }
        }
    }

    enum Collection: String, Codable, CaseIterable {
        case library = "本地书库", favorites = "收藏", history = "阅读历史"
    }

    enum Style: String, Codable, CaseIterable {
        case list = "列表", grid = "网格", carousel = "横向书架"
    }

    let id: String
    let kind: Kind
    var enabled = true
    var collection = Collection.library {
        didSet { if oldValue != collection { grant = nil } }
    }
    var style = Style.list
    var unreadOnly = false
    private var grant: Collection?

    init(_ kind: Kind, enabled: Bool = true) {
        id = kind == .ranking ? UUID().uuidString : kind.moduleID
        self.kind = kind
        self.enabled = enabled
        if kind == .daily { style = .carousel }
    }

    var authorized: Bool { kind != .ranking || grant == collection }
    mutating func authorize(_ allowed: Bool) { grant = allowed ? collection : nil }

    var heading: String {
        switch kind {
        case .shortcuts, .recent: return kind.label
        case .ranking, .daily: return kind.label + " · " + collection.rawValue
        }
    }
}

// All Apple editors pass native slot IDs to the same placement API. Only
// rendering needs dotted catalog IDs, so saved UUIDs and grants stay intact.
extension LayoutConfig {
    func editing(_ change: LayoutChange, id: String, target: String = "", removable: [String] = []) -> LayoutConfig {
        editLayout(config: self, editable: orderedIds, removable: removable,
                   change: change, id: id, target: target)
    }

    func moving(_ id: String, by offset: Int) -> LayoutConfig {
        guard let index = orderedIds.firstIndex(of: id),
              offset >= -index, offset < orderedIds.count - index else { return self }
        return editing(.move, id: id, target: orderedIds[index + offset])
    }
}

struct LocalLayout: Codable, Equatable {
    static let maximumInstances = Int(layoutLimit())
    static let registered: [LocalModule.Kind] = {
        let kinds = LocalModule.Kind.allCases
        let registry = registerLayout(candidates: kinds.map {
            LayoutCandidate(id: $0.moduleID, apiVersion: 1, defaultOrder: $0.defaultOrder, builtIn: true)
        })
        return registry.registered.map { kinds[Int($0)] }
    }()

    // Layouts written before the schema field was added also use v1 placement.
    private var schemaVersion: Int32? = 1
    var slots: [LocalModule]

    init(_ slots: [LocalModule]? = nil) {
        self.slots = slots ?? Self.registered.filter { $0.defaultOrder != nil }.map { LocalModule($0) }
    }

    init(shortcuts: Bool, recent: Bool) {
        self.init()
        setEnabled(shortcuts, for: LocalModule.Kind.shortcuts.moduleID)
        setEnabled(recent, for: LocalModule.Kind.recent.moduleID)
    }

    private var config: LayoutConfig {
        LayoutConfig(schemaVersion: schemaVersion ?? 1, orderedIds: slots.map(\.id),
                     hiddenIds: slots.filter { !$0.enabled }.map(\.id), isCustomized: true)
    }

    var valid: Bool {
        layoutValid(config: config, expected: slots.map(\.id)) && slots.allSatisfy { slot in
            Self.registered.contains(slot.kind) &&
                (slot.kind == .ranking ? UUID(uuidString: slot.id) != nil : slot.id == slot.kind.moduleID)
        }
    }

    var visible: [LocalModule] {
        guard valid else { return [] }
        let entries = slots.map {
            LayoutEntry(id: $0.kind == .ranking ? "local.ranking." + $0.id : $0.id, hiddenByDefault: !$0.enabled)
        }
        guard let resolved = try? resolveLayout(entries: entries, config: nil) else { return [] }
        let byID = Dictionary(uniqueKeysWithValues: zip(entries.map(\.id), slots))
        return resolved.visibleIds.compactMap { byID[$0] }
    }

    func canAdd(_ kind: LocalModule.Kind) -> Bool {
        Self.registered.contains(kind) && valid &&
            layoutCanAdd(config: config, id: kind.moduleID, repeatable: kind == .ranking)
    }

    private mutating func apply(_ updated: LayoutConfig, adding new: LocalModule? = nil) {
        guard valid else { return }
        var byID = Dictionary(uniqueKeysWithValues: slots.map { ($0.id, $0) })
        if let new { byID[new.id] = new }
        let hidden = Set(updated.hiddenIds)
        slots = updated.orderedIds.compactMap { id in
            guard var slot = byID[id] else { return nil }
            slot.enabled = !hidden.contains(id)
            return slot
        }
    }

    mutating func add(_ kind: LocalModule.Kind) {
        guard canAdd(kind) else { return }
        let slot = LocalModule(kind)
        apply(config.editing(.add, id: slot.id), adding: slot)
    }

    mutating func duplicate(_ id: String) {
        guard let source = slots.first(where: { $0.id == id }), source.kind == .ranking else { return }
        // A new ranking needs its own grant, even for the same collection.
        var copy = LocalModule(.ranking)
        copy.collection = source.collection
        copy.style = source.style
        apply(config.editing(.copy, id: id, target: copy.id, removable: config.orderedIds), adding: copy)
    }

    mutating func move(_ id: String, by offset: Int) { apply(config.moving(id, by: offset)) }

    mutating func setEnabled(_ enabled: Bool, for id: String) {
        apply(config.editing(enabled ? .show : .hide, id: id))
    }

    mutating func remove(_ id: String) {
        apply(config.editing(.remove, id: id, removable: config.orderedIds))
    }
}

/// Page keys are archive paths. Never infer a saved position from a chapter's display name.
struct ComicIndex: Decodable, Equatable {
    struct Page: Decodable, Equatable {
        let key, group, chapter: String
        var heading: String { [group, chapter].filter { !$0.isEmpty }.joined(separator: " · ") }
    }

    let title, cover: String
    let missing: Bool
    let resume: Int
    let pages: [Page]

    var chapters: [Int] {
        pages.indices.filter { index in
            index == 0 || pages[index - 1].group != pages[index].group ||
                pages[index - 1].chapter != pages[index].chapter
        }
    }

    // Keep a restored or explicitly selected page at the start of its spread.
    // A final unpaired page always stays on its own, including when going back.
    func spread(at index: Int, mirrored: Bool) -> [Int] {
        guard pages.indices.contains(index) else { return [] }
        let other = index + 1
        guard pages.indices.contains(other), pages[index].group == pages[other].group,
              pages[index].chapter == pages[other].chapter else { return [index] }
        return mirrored ? [other, index] : [index, other]
    }

    func previousSpread(before index: Int, chapters: [Int]) -> Int {
        guard let start = chapters.last(where: { $0 < index }) else { return -1 }
        if chapters.contains(index) && !(index - start).isMultiple(of: 2) { return index - 1 }
        return max(start, index - 2)
    }

    func position(at index: Int, chapters: [Int]) -> String {
        guard pages.indices.contains(index), let start = chapters.last(where: { $0 <= index }) else { return "" }
        let end = chapters.first(where: { $0 > index }) ?? pages.count
        let name = pages[index].heading
        return (name.isEmpty ? "" : name + " · ") + "第 \(index - start + 1) / \(end - start) 页"
    }
}

enum ComicFile {
    static let extensions = ["pdf", "zip", "cbz", "7z", "cb7"]

    static func regular(_ url: URL) throws -> Bool {
        let info = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        return info.isRegularFile == true && info.isSymbolicLink != true
    }

    static func supports(_ url: URL) -> Bool {
        extensions.contains(url.pathExtension.lowercased()) && (try? regular(url)) == true
    }

    static func index(_ file: URL, verify: Bool = false, key: String = "", fallback: Int = 0) throws -> ComicIndex {
        let json = try comicIndex(path: file.path, verify: verify, savedKey: key, fallback: UInt32(clamping: fallback))
        let index = try JSONDecoder().decode(ComicIndex.self, from: Data(json.utf8))
        guard index.pages.indices.contains(index.resume) else { throw CocoaError(.fileReadCorruptFile) }
        return index
    }

    static func collect(_ folder: URL, to destination: URL) throws {
        try comicFromFolder(path: folder.path, destination: destination.path)
    }

    static func bytes(_ file: URL, key: String) throws -> Data {
        try comicPage(path: file.path, key: key)
    }
}

enum ReadingFlow: String, CaseIterable {
    case forward = "向右分页", reversed = "向左分页", downward = "向下分页"
    case continuous = "向下连续", across = "向右连续", backwards = "向左连续"

    var vertical: Bool { self == .downward || self == .continuous }
    var mirrored: Bool { self == .reversed || self == .backwards }
    var strip: Bool { self == .continuous || self == .across || self == .backwards }

    func index(at offset: Int, count: Int) -> Int { mirrored ? count - offset - 1 : offset }

    func swipe(x: CGFloat, y: CGFloat) -> Int {
        guard !strip, vertical ? abs(y) > abs(x) : abs(x) > abs(y) else { return 0 }
        return ((vertical ? y : x) < 0) != mirrored ? 1 : -1
    }
}
