import Foundation
import ReVeneraCore

/// A read grant belongs to exactly one module and its current collection.
struct LocalModule: Identifiable, Codable, Hashable {
    enum Kind: String, Codable, CaseIterable {
        case shortcuts, recent, daily, ranking, sourceDaily, sourceRanking

        var online: Bool { self == .sourceDaily || self == .sourceRanking }
        var repeatable: Bool { self == .ranking || online }

        var moduleID: String {
            switch self {
            case .sourceDaily: return "online.daily"
            case .sourceRanking: return "online.ranking"
            default: return "local." + rawValue
            }
        }

        fileprivate var defaultOrder: Int32? {
            switch self {
            case .shortcuts: return 0
            case .recent: return 1
            case .daily, .ranking, .sourceDaily, .sourceRanking: return nil
            }
        }

        var label: String {
            switch self {
            case .shortcuts: return "快捷入口"
            case .recent: return "继续阅读"
            case .daily: return "每日推荐"
            case .ranking: return "本地阅读榜"
            case .sourceDaily: return "漫画源推荐"
            case .sourceRanking: return "漫画源排行"
            }
        }
    }

    enum Collection: String, Codable, CaseIterable {
        case library = "本地书库", favorites = "收藏", history = "阅读历史"

        var scope: String {
            switch self {
            case .library: return "library"
            case .favorites: return "favorites"
            case .history: return "history"
            }
        }
    }

    enum Style: String, Codable, CaseIterable {
        case list = "列表", grid = "网格", carousel = "横向书架"
    }

    let id: String
    let kind: Kind
    var enabled = true
    var collection = Collection.library {
        didSet {
            if oldValue != collection {
                authorize(false)
                if collection == .history { unreadOnly = false }
            }
        }
    }
    var style = Style.list
    var unreadOnly = false
    static let limits = [1, 3, 6, 9, 10]
    private var count: Int?
    var limit: Int {
        get { count ?? 10 }
        set { if Self.limits.contains(newValue) { count = newValue } }
    }

    private var grant: Collection?
    // Old daily slots had implicit access to the saved local scope only.
    // A new identity on each grant also invalidates cards after re-approval.
    private var grantRevision: UUID?
    private(set) var sourceKey: String?
    private(set) var period: String?
    private(set) var channel: String?
    private var approvedScript: String?
    private var extraSources: [String]?
    private var extraScripts: [String: String]?
    private var tagText: String?

    static let maxSources = 64
    static let maxTags = 32

    var additionalSources: [String] { extraSources ?? [] }
    var sourceKeys: [String] { (sourceKey.map { [$0] } ?? []) + additionalSources }
    var tagInput: String {
        get { tagText ?? "" }
        set {
            guard kind == .sourceDaily, newValue != tagInput else { return }
            tagText = newValue.isEmpty ? nil : newValue
            approveScript(nil)
        }
    }

    var tags: [String] {
        var seen = Set<String>()
        return tagInput.split { $0 == "," || $0 == "，" || $0.isNewline }.compactMap {
            let tag = $0.trimmingCharacters(in: .whitespacesAndNewlines)
            return !tag.isEmpty && seen.insert(tag).inserted ? tag : nil
        }
    }

    var validTags: Bool {
        let labels = tags
        return labels.count <= Self.maxTags && labels.allSatisfy { $0.utf8.count <= 4096 }
    }

    var mixed: Bool { kind == .sourceDaily && (!additionalSources.isEmpty || !tags.isEmpty) }

    mutating func includeSource(_ key: String, enabled: Bool) {
        guard kind == .sourceDaily, sourceKey != nil, key != sourceKey, !key.isEmpty,
              additionalSources.contains(key) != enabled else { return }
        var chosen = additionalSources
        if enabled {
            guard sourceKeys.count < Self.maxSources else { return }
            chosen.append(key)
        } else {
            chosen.removeAll { $0 == key }
        }
        extraSources = chosen.isEmpty ? nil : chosen
        approveScript(nil)
    }

    init(_ kind: Kind, enabled: Bool = true) {
        id = kind.repeatable ? UUID().uuidString : kind.moduleID
        self.kind = kind
        self.enabled = enabled
        if kind == .daily || kind == .sourceDaily {
            style = .carousel
            grantRevision = UUID()
        }
    }

    var authorized: Bool {
        if kind.online {
            let keys = sourceKeys
            return approvedScript?.utf8.count == 64 && grantRevision != nil && validTags &&
                !keys.isEmpty && keys.count <= Self.maxSources && Set(keys).count == keys.count &&
                additionalSources.allSatisfy { extraScripts?[$0]?.utf8.count == 64 }
        }
        return (kind == .daily && grantRevision == nil) || grant == collection
    }

    mutating func authorize(_ allowed: Bool) {
        guard !kind.online else { return }
        grantRevision = UUID()
        grant = allowed ? collection : nil
    }

    mutating func chooseSource(_ key: String?, period: String?) {
        guard kind.online, key != sourceKey || period != self.period else { return }
        sourceKey = key
        extraSources = nil
        channel = nil
        self.period = kind == .sourceRanking ? period : nil
        approveScript(nil)
    }

    mutating func chooseChannel(_ id: String?) {
        guard kind == .sourceDaily, sourceKey != nil, channel != id else { return }
        channel = id
        approveScript(nil)
    }

    mutating func approveScript(_ digest: String?, additional: [String: String] = [:]) {
        guard kind.online else { return }
        grantRevision = UUID()
        approvedScript = digest
        extraScripts = digest == nil || additional.isEmpty ? nil : additional
    }

    func approves(_ digest: String?, additional: [String: String] = [:]) -> Bool {
        kind.online && authorized && approvedScript == digest && digest?.utf8.count == 64 &&
            (extraScripts ?? [:]) == additional
    }

    fileprivate var access: ModuleAccess {
        var actions = ["read", "open-details"]
        if kind == .daily || kind.online { actions.append("refresh") }
        if kind == .sourceRanking { actions.append("query-ranking") }
        let revision = [grantRevision?.uuidString ?? "v1", style.rawValue, String(limit), String(unreadOnly),
                        approvedScript ?? "", period ?? "", channel.map { "id:" + $0 } ?? "first"]
        return ModuleAccess(instance: id, revision: revision.joined(separator: "/"), capability: kind.moduleID,
                            scope: kind.online ? sourceKey ?? "" : collection.scope,
                            actions: actions, enabled: enabled, granted: authorized)
    }

    // Use the civil date in the reader's time zone, independent of locale,
    // preferred calendar and the duration of days with a DST transition.
    static func day(_ date: Date, zone: TimeZone = .current) -> Int32 {
        let seconds = date.timeIntervalSince1970 + Double(zone.secondsFromGMT(for: date))
        return Int32(floor(seconds / 86_400))
    }

    func selection(_ books: [HomeBook], day: Int32, batch: Int32, seed: Int32 = 0) -> HomeSelection {
        homeLocal(books: books, scope: collection.scope, unreadOnly: kind == .daily && unreadOnly,
                  ranking: kind == .ranking, day: day, seed: seed, limit: Int32(clamping: limit), batch: batch)
    }

    var heading: String {
        let label = NSLocalizedString(kind.label, comment: "")
        switch kind {
        case .shortcuts, .recent, .sourceDaily, .sourceRanking: return label
        case .ranking, .daily: return label + " · " + NSLocalizedString(collection.rawValue, comment: "")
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
            Self.registered.contains(slot.kind) && LocalModule.limits.contains(slot.limit) &&
                (slot.kind.repeatable ? UUID(uuidString: slot.id) != nil : slot.id == slot.kind.moduleID)
        }
    }

    var visible: [LocalModule] {
        guard valid else { return [] }
        let entries = slots.map {
            LayoutEntry(id: $0.kind.repeatable ? $0.kind.moduleID + "." + $0.id : $0.id, hiddenByDefault: !$0.enabled)
        }
        guard let resolved = try? resolveLayout(entries: entries, config: nil) else { return [] }
        let byID = Dictionary(uniqueKeysWithValues: zip(entries.map(\.id), slots))
        return resolved.visibleIds.compactMap { byID[$0] }
    }

    func permits(_ action: String, for rendered: LocalModule, editing: Bool = false) -> Bool {
        let live = slots.first { $0.id == rendered.id }
        return valid && homePermits(rendered: rendered.access, current: live?.access, editing: editing,
                                    action: action, externalAllowed: false)
    }

    func canAdd(_ kind: LocalModule.Kind) -> Bool {
        Self.registered.contains(kind) && valid &&
            layoutCanAdd(config: config, id: kind.moduleID, repeatable: kind.repeatable)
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
        guard let source = slots.first(where: { $0.id == id }), source.kind.repeatable else { return }
        // Copies inherit presentation and scope, never consent.
        var copy = LocalModule(source.kind)
        copy.chooseSource(source.sourceKey, period: source.period)
        copy.chooseChannel(source.channel)
        for key in source.additionalSources { copy.includeSource(key, enabled: true) }
        copy.tagInput = source.tagInput
        copy.collection = source.collection
        copy.style = source.style
        copy.limit = source.limit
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

    func spread(at index: Int, chapters: [Int], paired: Bool = true) -> ReaderSpread {
        readerSpread(page: Int32(clamping: index), total: Int32(clamping: pages.count),
                     starts: chapters.map(Int32.init(clamping:)), columns: paired ? 2 : 1, firstSingle: false)
    }

    func position(at index: Int, chapters: [Int]) -> String {
        guard pages.indices.contains(index), let start = chapters.last(where: { $0 <= index }) else { return "" }
        let end = chapters.first(where: { $0 > index }) ?? pages.count
        let name = pages[index].heading
        let number = readerPageNumber(page: Int32(clamping: index - start), fromOne: false, toOne: true)
        return (name.isEmpty ? "" : name + " · ") + "第 \(number) / \(end - start) 页"
    }
}

extension ReaderSpread {
    func pages(mirrored: Bool) -> [Int] {
        let logical = Int(first)..<(Int(first) + Int(count))
        return mirrored ? Array(logical.reversed()) : Array(logical)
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
