import Foundation
import ReVeneraCore

/// A ranking grant belongs to exactly one module and its current local collection.
struct LocalModule: Identifiable, Codable, Equatable {
    enum Kind: String, Codable, CaseIterable {
        case shortcuts, recent, daily, ranking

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
        id = kind == .ranking ? UUID().uuidString : "local." + kind.rawValue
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

struct LocalLayout: Codable, Equatable {
    // Keep the same total (including hidden instances) as Android HomeLayoutConfig.
    static let maximumInstances = 128
    var slots: [LocalModule]

    init(_ slots: [LocalModule] = [LocalModule(.shortcuts), LocalModule(.recent)]) {
        self.slots = slots
    }

    var visible: [LocalModule] { slots.filter(\.enabled) }
    var valid: Bool {
        slots.count <= Self.maximumInstances && Set(slots.map(\.id)).count == slots.count && slots.allSatisfy { slot in
            slot.kind == .ranking ? UUID(uuidString: slot.id) != nil : slot.id == "local." + slot.kind.rawValue
        }
    }

    func canAdd(_ kind: LocalModule.Kind) -> Bool {
        slots.count < Self.maximumInstances && (kind == .ranking || !slots.contains { $0.kind == kind })
    }

    mutating func add(_ kind: LocalModule.Kind) {
        if canAdd(kind) { slots.append(LocalModule(kind)) }
    }

    mutating func move(_ id: String, by offset: Int) {
        guard let index = slots.firstIndex(where: { $0.id == id }),
              offset >= -index, offset < slots.count - index else { return }
        slots.swapAt(index, index + offset)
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
