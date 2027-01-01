import Foundation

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
    let discover, categories: [BrowseChoice]
    let filters, categoryFilters: [BrowseFilter]
    let tags: [String]
    let suggest: Bool
}

struct BrowseTags: Decodable {
    let tags: [String]
}

struct BrowseBook: Decodable, Equatable {
    let key, id, title, subtitle, cover: String
    let tags: [String]
    let details: Bool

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

struct BrowseChapter: Decodable, Equatable, Hashable {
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

    var groups: [String] {
        var seen = Set<String>()
        return chapters.map(\.group).filter { seen.insert($0).inserted }
    }
}

struct BrowsePages: Decodable { let images: [String] }
struct BrowseImage: Decodable { let bytes: String }

/// Only stable IDs and a zero-based page survive restart. Opaque image
/// references and network responses stay in the originating session.
struct BrowseProgress: Codable, Equatable {
    let book: BrowseIdentity
    let chapter, group: String
    let page: Int

    init(book: BrowseIdentity, chapter: BrowseChapter, page: Int) {
        self.book = book
        self.chapter = chapter.id
        group = chapter.group
        self.page = max(0, page)
    }

    func matches(_ identity: BrowseIdentity, _ item: BrowseChapter) -> Bool {
        book == identity && item.id == chapter && item.group == group
    }
}

struct BrowsePreferences: Codable {
    private(set) var searches = [String]()
    private(set) var targets = [String]()
    private(set) var progress = [BrowseProgress]()

    mutating func remember(_ text: String) {
        let term = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty, term.count <= 256, !term.contains("://") else { return }
        searches.removeAll { $0 == term }
        searches.insert(term, at: 0)
        searches = Array(searches.prefix(50))
    }

    mutating func forget(_ text: String?) {
        if let text { searches.removeAll { $0 == text } } else { searches.removeAll() }
    }

    mutating func choose(_ keys: [String]) { targets = keys }

    func active(in keys: [String], defaultKey: String) -> [String] {
        let valid = keys.filter { targets.contains($0) }
        if !valid.isEmpty { return valid }
        if keys.contains(defaultKey) { return [defaultKey] }
        return Array(keys.prefix(1))
    }

    mutating func record(_ point: BrowseProgress) {
        progress.removeAll { $0.book == point.book && $0.group == point.group && $0.chapter == point.chapter }
        progress.insert(point, at: 0)
    }

    func last(in detail: BrowseDetail) -> BrowseProgress? {
        progress.first { entry in
            entry.book == detail.book.identity && detail.chapters.contains { entry.matches(detail.book.identity, $0) }
        }
    }

    func page(_ identity: BrowseIdentity, chapter: BrowseChapter) -> Int {
        progress.first { $0.matches(identity, chapter) }?.page ?? 0
    }
}
