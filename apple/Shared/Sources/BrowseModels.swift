import Foundation
import ReVeneraCore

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

    var preferenceID: String { readerIdentity(first: source, second: comic) }
    // The Apple archive and notification identifiers store the digest as bytes.
    var digest: Data { Data(positionHex: preferenceID)! }

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.preferenceID == rhs.preferenceID }
    func hash(into hasher: inout Hasher) { hasher.combine(preferenceID) }
}

struct BrowsePage: Decodable {
    let comics: [BrowseBook]
    let more: Bool
    let cursor: String
    var lastPage: Int32?
}

enum BrowseKind: String, Decodable { case search, discover, category, rank }

struct BrowseTagTarget: Decodable {
    let kind: BrowseKind
    let keyword, channel: String
    let options: [String]
}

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
    private var knownCursors = [String]()
    private var lastPage: Int32?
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
                                    cursor: cursor, knownCursors: knownCursors, lastPage: lastPage, lane: lane)
        return Load(request: request, generation: generation)
    }

    @discardableResult
    mutating func accept(_ response: BrowsePage, for load: Load) -> Bool {
        guard load.generation == generation, let query,
              response.comics.allSatisfy({ $0.key == query.key }) else { return false }
        generation = UUID()
        page += 1
        cursor = response.cursor
        if !cursor.isEmpty {
            knownCursors.append(cursor)
            if knownCursors.count > 32 { knownCursors.removeFirst() }
        }
        lastPage = response.lastPage
        more = response.more
        for book in response.comics where seen.insert(book.identity).inserted { books.append(book) }
        return true
    }
}

struct BrowseChapter: Codable, Equatable, Hashable {
    let id, title, group: String

    var positionKey: String { readerIdentity(first: group, second: id) }
    var reader: ReaderChapter { ReaderChapter(group: group, id: id, legacy: "") }

    var label: String {
        [group, title].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

struct BrowseDetailTag: Decodable {
    let keyword, namespace, label: String
}

struct BrowseDetail: Decodable {
    let book: BrowseBook
    let author, description, rating: String
    let chapters: [BrowseChapter]
    let related: [BrowseBook]
    let thumbnails, comments: [String]
    var archives: Bool?
    var remote: Bool?
    var updateTime: String?
    var tagTarget: Bool?
    var tagNamespaces: [String: String]?
    var tagEntries: [BrowseDetailTag]?

    var displayTags: [BrowseDetailTag] {
        if let tagEntries, !tagEntries.isEmpty { return tagEntries }
        return book.tags.map { BrowseDetailTag(keyword: $0, namespace: tagNamespaces?[$0] ?? "", label: $0) }
    }

    func target(for tag: BrowseDetailTag) -> SourceRequest {
        SourceRequest(op: "tagTarget", key: book.key, keyword: tag.keyword, namespace: tag.namespace)
    }

    // A saved image or download supplies the complete chapter identity. Never
    // use a missing volume as a wildcard, or guess between duplicate entries.
    func index(of chapter: BrowseChapter) -> Int? {
        let mark = ReaderMark(key: chapter.positionKey, page: 0)
        let point = readerTarget(chapters: chapters.map(\.reader), marks: [mark], complete: false, selected: nil)
        return point.kind == .resumed ? Int(point.index) : nil
    }

    func adjacent(to index: Int, by distance: Int) -> Int? {
        let ids = Dictionary(uniqueKeysWithValues: groups.enumerated().map { ($0.element, Int32(clamping: $0.offset)) })
        return readerAdjacent(groups: chapters.map { ids[$0.group] }, index: Int32(clamping: index),
                              delta: Int32(clamping: distance)).map(Int.init)
    }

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
    private var storage = Archive<Position>()

    init(saved: Data? = nil) {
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
                                              page: ReaderPage.number($0.page), total: 0) }
    }

    mutating func merge(positions: [OnlinePosition]) {
        var incoming = [Position]()
        var seen = Set<Data>()
        for entry in positions.prefix(Self.limit) {
            guard entry.page > 0, let book = Data(positionHex: entry.book),
                  let chapter = Data(positionHex: entry.chapter), seen.insert(book + chapter).inserted else { continue }
            incoming.append(Position(book: book, chapter: chapter, page: ReaderPage.index(entry.page)))
        }
        for old in storage.progress where incoming.count < Self.limit && seen.insert(old.book + old.chapter).inserted {
            incoming.append(old)
        }
        storage.progress = incoming
    }

    func hasRead(_ identity: BrowseIdentity) -> Bool {
        let digest = identity.digest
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

    mutating func record(_ identity: BrowseIdentity, chapter: BrowseChapter, page: Int) {
        let point = Position(book: identity.digest, chapter: Data(positionHex: chapter.positionKey)!,
                             page: ReaderPage.clamped(page, count: Int(Int32.max)))
        guard storage.progress.first != point else { return }
        storage.progress.removeAll { $0.book == point.book && $0.chapter == point.chapter }
        storage.progress.insert(point, at: 0)
        if storage.progress.count > Self.limit { storage.progress.removeLast() }
    }

    func target(in detail: BrowseDetail, fullCatalog: Bool = true, selected: Int? = nil) -> ReaderTarget {
        let digest = detail.book.identity.digest
        let marks = storage.progress.filter { $0.book == digest }.map {
            ReaderMark(key: $0.chapter.lowercaseHex, page: Int32(clamping: $0.page))
        }
        return readerTarget(chapters: detail.chapters.map(\.reader), marks: marks, complete: fullCatalog,
                            selected: selected.map(Int32.init(clamping:)))
    }

    func last(in detail: BrowseDetail, fullCatalog: Bool = true) -> (index: Int, page: Int)? {
        let point = target(in: detail, fullCatalog: fullCatalog)
        return point.kind == .resumed ? (Int(point.index), Int(point.page)) : nil
    }

    func resume(in detail: BrowseDetail, fullCatalog: Bool) throws -> (index: Int, page: Int) {
        guard !detail.chapters.isEmpty else { throw SourceFailure("incomplete") }
        let point = target(in: detail, fullCatalog: fullCatalog)
        guard point.kind == .resumed || point.kind == .unread else { throw SourceFailure("missing_chapter") }
        return (Int(point.index), Int(point.page))
    }
}
