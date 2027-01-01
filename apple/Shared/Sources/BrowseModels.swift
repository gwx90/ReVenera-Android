import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

struct BrowseChoice: Decodable, Identifiable, Equatable {
    let id, title: String
}

struct BrowseFilter: Decodable, Equatable {
    let title: String
    let options: [BrowseChoice]
    let value: String

    func selected(_ candidate: String?) -> String {
        if let candidate, options.contains(where: { $0.id == candidate }) { return candidate }
        return value
    }
}

struct BrowseInfo: Decodable {
    let search, details, read: Bool
    var remote: Bool?
    let discover, categories: [BrowseChoice]
    let filters, categoryFilters: [BrowseFilter]
    let tags: [String]
    let suggest: Bool
}

struct BrowseTags: Decodable {
    let tags: [String]
}

struct BrowseBook: Codable, Equatable {
    let key, id, title, subtitle, cover: String
    let tags: [String]
    let details: Bool

    var favoriteId: String?

    var identity: BrowseIdentity { BrowseIdentity(source: key, comic: id) }
}

struct BrowseIdentity: Hashable, Codable {
    let source, comic: String
}

struct BrowsePage: Decodable {
    let comics: [BrowseBook]
    let more: Bool
    let cursor: String
}

enum BrowseKind: String { case search, discover, category, rank }

struct BrowseQuery: Equatable {
    let key: String
    let revision: Int
    let kind: BrowseKind
    var keyword = ""
    var channel = ""
    var options = [String]()
    var language = ""

    // B1 only appends the language option for these two source keys.
    var supportsLanguage: Bool {
        kind == .search && (key == "nhentai" || key == "ehentai") && !keyword.contains("language:")
    }
}

/// Each source owns its pagination state. A failure never advances the cursor.
struct BrowseListing {
    private(set) var query: BrowseQuery?
    private(set) var books = [BrowseBook]()
    private(set) var more = false
    private(set) var page = 0
    private var cursor = ""
    private var generation = UUID()
    private var seen = Set<BrowseIdentity>()

    struct Load {
        let request: SourceRequest
        let generation: UUID
    }

    mutating func begin(_ current: BrowseQuery, lane: String, reset: Bool = false) -> Load {
        if current != query || reset {
            self = BrowseListing()
            query = current
        }
        generation = UUID()
        let request = SourceRequest(op: "feed", key: current.key, kind: current.kind.rawValue,
                                    keyword: current.keyword, channel: current.channel,
                                    options: current.options, language: current.supportsLanguage ? current.language : "",
                                    page: page + 1,
                                    cursor: cursor, lane: lane)
        return Load(request: request, generation: generation)
    }

    @discardableResult
    mutating func accept(_ response: BrowsePage, for load: Load) -> Bool {
        guard load.generation == generation, let query,
              response.comics.allSatisfy({ $0.key == query.key }) else { return false }
        generation = UUID()
        page += 1
        cursor = response.cursor
        more = response.more
        for book in response.comics where seen.insert(book.identity).inserted { books.append(book) }
        return true
    }
}

struct BrowseChapter: Codable, Equatable, Hashable {
    let id, title, group: String

    var label: String {
        [group, title].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

struct BrowseDetail: Decodable {
    let book: BrowseBook
    let author, description, rating: String
    let chapters: [BrowseChapter]
    let related: [BrowseBook]
    let thumbnails, comments: [String]
    var remote: Bool?
    var updateTime: String?

    var groups: [String] {
        var seen = Set<String>()
        return chapters.map(\.group).filter { seen.insert($0).inserted }
    }
}

struct BrowsePages: Decodable { let images: [String] }
struct BrowseImage: Decodable { let bytes: String }

struct BrowsePreferences {
    private struct Position: Codable, Equatable {
        let book, chapter: Data
        let page: Int
    }

    private struct LegacyPosition: Codable {
        let book: BrowseIdentity
        let chapter, group: String
        let page: Int
    }

    private struct Archive<Entry: Codable>: Codable {
        var searches = [String]()
        var targets: [String]?
        var progress = [Entry]()
    }

    private static let limit = 2048
    private let digest: (Data) -> Data
    private var storage = Archive<Position>()

    #if canImport(CryptoKit)
    static func fingerprint(_ input: Data) -> Data { Data(SHA256.hash(data: input)) }
    #endif

    init(saved: Data? = nil, digest: @escaping (Data) -> Data) {
        self.digest = digest
        guard let saved else { return }
        let decoder = JSONDecoder()
        if let archive = try? decoder.decode(Archive<Position>.self, from: saved) {
            storage = archive
            storage.progress = archive.progress.prefix(Self.limit).filter { (0..<Int.max).contains($0.page) }
        } else if let legacy = try? decoder.decode(Archive<LegacyPosition>.self, from: saved) {
            storage.searches = legacy.searches
            storage.targets = legacy.targets
            for mark in legacy.progress.prefix(Self.limit).reversed() {
                record(mark.book, chapter: BrowseChapter(id: mark.chapter, title: "", group: mark.group), page: mark.page)
            }
        } else {
            // An unreadable selection cannot authorize a different search target.
            storage.targets = []
        }
    }

    var encoded: Data? { try? JSONEncoder().encode(storage) }
    var searches: [String] { storage.searches }

    var positions: [OnlinePosition] {
        storage.progress.map { OnlinePosition(book: $0.book.lowercaseHex, chapter: $0.chapter.lowercaseHex,
                                              page: $0.page + 1, total: 0) }
    }

    mutating func merge(positions: [OnlinePosition]) {
        var incoming = [Position]()
        var seen = Set<Data>()
        for entry in positions.prefix(Self.limit) {
            guard entry.page > 0, let book = Data(positionHex: entry.book),
                  let chapter = Data(positionHex: entry.chapter), seen.insert(book + chapter).inserted else { continue }
            incoming.append(Position(book: book, chapter: chapter, page: entry.page - 1))
        }
        for old in storage.progress where incoming.count < Self.limit && seen.insert(old.book + old.chapter).inserted {
            incoming.append(old)
        }
        storage.progress = incoming
    }

    func hasRead(_ identity: BrowseIdentity) -> Bool {
        let digest = key(identity.source, identity.comic)
        return storage.progress.contains { $0.book == digest }
    }

    mutating func remember(_ text: String) {
        let term = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty, term.count <= 256, !term.contains("://") else { return }
        storage.searches.removeAll { $0 == term }
        storage.searches.insert(term, at: 0)
        storage.searches = Array(storage.searches.prefix(50))
    }

    mutating func forget(_ text: String?) {
        if let text { storage.searches.removeAll { $0 == text } } else { storage.searches.removeAll() }
    }

    mutating func choose(_ keys: [String]) { storage.targets = keys }

    func active(in keys: [String], defaultKey: String) -> [String] {
        if let targets = storage.targets { return keys.filter { targets.contains($0) } }
        if keys.contains(defaultKey) { return [defaultKey] }
        return Array(keys.prefix(1))
    }

    // Source IDs can be URLs. Hash length-prefixed pairs so neither the
    // signed URLs nor ambiguous joins of group and chapter reach disk.
    private func key(_ first: String, _ second: String) -> Data {
        var data = Data("\(first.utf8.count):".utf8)
        data.append(contentsOf: first.utf8)
        data.append(contentsOf: second.utf8)
        return digest(data)
    }

    mutating func record(_ identity: BrowseIdentity, chapter: BrowseChapter, page: Int) {
        let point = Position(book: key(identity.source, identity.comic), chapter: key(chapter.group, chapter.id),
                             page: min(Int.max - 1, max(0, page)))
        guard storage.progress.first != point else { return }
        storage.progress.removeAll { $0.book == point.book && $0.chapter == point.chapter }
        storage.progress.insert(point, at: 0)
        if storage.progress.count > Self.limit { storage.progress.removeLast() }
    }

    func last(in detail: BrowseDetail, fullCatalog: Bool = true) -> (index: Int, page: Int)? {
        let book = key(detail.book.key, detail.book.id)
        guard let latest = storage.progress.first(where: { $0.book == book }) else { return nil }
        if let index = detail.chapters.firstIndex(where: { key($0.group, $0.id) == latest.chapter }) {
            return (index, latest.page)
        }
        // An Android entry can lack its group. Accept an ungrouped ID only
        // in a complete catalog where it identifies a single chapter. An
        // older exact position for that same chapter still takes precedence.
        guard fullCatalog,
              let index = detail.chapters.firstIndex(where: { !$0.group.isEmpty && key("", $0.id) == latest.chapter })
        else { return nil }
        let chapter = detail.chapters[index]
        guard detail.chapters.filter({ $0.id == chapter.id }).count == 1 else { return nil }
        return (index, page(detail.book.identity, chapter: chapter, catalog: detail.chapters))
    }

    /// Starting the first chapter is safe only for a new book. Never let
    /// auto-resume silently replace an unavailable saved chapter.
    func resume(in detail: BrowseDetail, fullCatalog: Bool) throws -> (index: Int, page: Int) {
        guard !detail.chapters.isEmpty else { throw SourceFailure("incomplete") }
        if let latest = last(in: detail, fullCatalog: fullCatalog) { return latest }
        guard !hasRead(detail.book.identity) else { throw SourceFailure("missing_chapter") }
        return (0, 0)
    }

    func page(_ identity: BrowseIdentity, chapter: BrowseChapter, catalog: [BrowseChapter]? = nil) -> Int {
        let book = key(identity.source, identity.comic)
        let id = key(chapter.group, chapter.id)
        if let point = storage.progress.first(where: { $0.book == book && $0.chapter == id }) { return point.page }
        guard let catalog, !chapter.group.isEmpty, catalog.filter({ $0.id == chapter.id }).count == 1 else { return 0 }
        let unknown = key("", chapter.id)
        return storage.progress.first { $0.book == book && $0.chapter == unknown }?.page ?? 0
    }
}
