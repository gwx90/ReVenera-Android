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
    var tagLabels: [String: String]?
    var ranking: [BrowseChoice]?

    func periods(for source: ManagedSource) -> [BrowseChoice] {
        ranking ?? source.periods.map { BrowseChoice(id: $0.id, title: $0.name) }
    }
}

struct BrowseTags: Decodable {
    let tags: [String]
    var tagLabels: [String: String]?
    var customTags: [String]?
}

struct BrowseTagInput: Decodable {
    let keyword: String
}

struct BrowseDirect: Decodable {
    let id: String?
    let details, link: Bool
}

struct BrowseBook: Codable, Equatable {
    let key, id, title, subtitle, cover: String
    let tags: [String]
    let details: Bool

    var favoriteId: String?
    var description: String?
    var tagLabels: [String: String]?

    var identity: BrowseIdentity { BrowseIdentity(source: key, comic: id) }
    var moduleKey: RuleBookKey { RuleBookKey(sourceKey: key, id: id) }
    var rule: RuleComic {
        RuleComic(key: moduleKey, title: title, subtitle: subtitle, description: description ?? "",
                  tags: tags + (tagLabels.map { Array($0.values) } ?? []))
    }

    static func visible(_ books: [Self], blocked: [String]) -> [Self] {
        guard !blocked.isEmpty else { return books }
        return sourceVisible(books: books.map(\.rule), blocked: blocked).map { books[Int($0)] }
    }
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

    var supportsLanguage: Bool {
        kind == .search && sourceLanguageFilter(key: key, keyword: keyword)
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
        return book.tags.map { BrowseDetailTag(keyword: $0, namespace: tagNamespaces?[$0] ?? "", label: book.tagLabels?[$0] ?? $0) }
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

/// An online entry can initially have only the digests from an old backup.
/// Local rows refer to the supplied snapshot, never a path from the network.
struct RecentRead: Identifiable {
    let id: String
    var local: Int?
    var book: BrowseBook?
    var page = 0
    var offline = false
}

struct BrowsePreferences {
    private struct Position: Codable, Equatable {
        let book, chapter: Data
        let page: Int
        var total: Int?
        var order: Int64?

        var row: ReaderEntry {
            ReaderEntry(book: book.lowercaseHex, chapter: chapter.lowercaseHex, order: order ?? 0)
        }
    }

    private struct Title: Codable {
        let key, id, title: String

        var book: BrowseBook {
            BrowseBook(key: key, id: id, title: title.isEmpty ? id : title, subtitle: "", cover: "", tags: [], details: true)
        }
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
        var titles: [String: Title]?
        var privateReading: Bool?
    }

    private var storage = Archive<Position>()

    init(saved: Data? = nil) {
        guard let saved else { return }
        let decoder = JSONDecoder()
        if let archive = try? decoder.decode(Archive<Position>.self, from: saved) {
            storage = archive
            storage.progress = archive.progress.filter {
                $0.book.count == 32 && $0.chapter.count == 32 && (0..<Int.max).contains($0.page)
            }
        } else if let legacy = try? decoder.decode(Archive<LegacyPosition>.self, from: saved) {
            storage.searches = legacy.searches
            storage.targets = legacy.targets
            storage.privateReading = legacy.privateReading
            let migrated = legacy.progress.map { mark in
                Position(book: mark.book.digest,
                         chapter: Data(positionHex: readerIdentity(first: mark.group, second: mark.chapter))!,
                         page: ReaderPage.clamped(mark.page, count: Int(Int32.max)))
            }
            apply(migrated)
            for mark in legacy.progress { rememberTitle(mark.book, title: "") }
        } else {
            // An unreadable selection cannot authorize a different search target.
            storage.targets = []
        }
        storage.searches = searchHistory(entries: storage.searches, add: nil, remove: nil, clear: false)
    }

    var encoded: Data? { try? JSONEncoder().encode(storage) }
    var searches: [String] { storage.searches }
    var privateReading: Bool {
        get { storage.privateReading ?? false }
        set { storage.privateReading = newValue }
    }

    var positions: [OnlinePosition] {
        storage.progress.map { OnlinePosition(book: $0.book.lowercaseHex, chapter: $0.chapter.lowercaseHex,
                                              page: ReaderPage.number($0.page), total: $0.total ?? 0) }
    }

    private mutating func apply(_ incoming: [Position], privateMode: Bool = false, deleted: [String] = []) {
        let rows = incoming + storage.progress
        let plan = readerHistory(rows: rows.map(\.row), incoming: Int32(clamping: incoming.count),
                                 privateMode: privateMode, deleted: deleted)
        storage.progress = plan.positions.map { rows[Int($0)] }
        for key in deleted { storage.titles?.removeValue(forKey: key) }
    }

    mutating func merge(positions: [OnlinePosition], order: Int64 = ReaderPage.stamp) {
        let rows = positions.compactMap { entry -> Position? in
            guard entry.page > 0, let book = Data(positionHex: entry.book),
                  let chapter = Data(positionHex: entry.chapter) else { return nil }
            if let hint = entry.android, let key = hint.key, let id = hint.id,
               readerIdentity(first: key, second: id) == entry.book {
                rememberTitle(BrowseIdentity(source: key, comic: id), title: hint.title ?? "")
            }
            return Position(book: book, chapter: chapter, page: ReaderPage.index(entry.page),
                            total: entry.total, order: order)
        }
        apply(rows)
    }

    mutating func clear(_ digests: [String]) { apply([], deleted: digests) }

    private mutating func rememberTitle(_ identity: BrowseIdentity, title: String) {
        guard let safe = readerTitle(source: identity.source, id: identity.comic, title: title) else { return }
        if storage.titles == nil { storage.titles = [:] }
        storage.titles?[identity.preferenceID] = Title(key: identity.source, id: identity.comic, title: safe)
    }

    mutating func link(_ book: BrowseBook) {
        guard !privateReading, hasRead(book.identity), storage.titles?[book.identity.preferenceID] == nil else { return }
        rememberTitle(book.identity, title: book.title)
    }

    func recent(local: [ReaderEntry] = [], saved: SavedLibrary? = nil) -> [RecentRead] {
        let rows = local + storage.progress.map(\.row)
        let plan = readerHistory(rows: rows, incoming: 0, privateMode: false, deleted: [])
        var known = [String: BrowseBook]()
        var downloads = [String: Set<String>]()
        if let saved {
            for item in saved.favorites where !item.book.local { known[item.book.identity.preferenceID] = item.book }
            for item in saved.pictures where !item.book.local { known[item.book.identity.preferenceID] = item.book }
            for job in saved.downloads {
                let key = job.book.identity.preferenceID
                known[key] = job.book
                if job.complete { downloads[key, default: []].insert(job.chapter.positionKey) }
            }
        }
        return plan.recent.map { index in
            let i = Int(index)
            let row = rows[i]
            if i < local.count { return RecentRead(id: row.book, local: i) }
            let book = known[row.book] ?? storage.titles?[row.book]?.book
            return RecentRead(id: row.book, book: book?.identity.preferenceID == row.book ? book : nil,
                              page: storage.progress[i - local.count].page,
                              offline: downloads[row.book]?.contains(row.chapter) == true)
        }
    }

    func hasRead(_ identity: BrowseIdentity) -> Bool {
        let digest = identity.digest
        return storage.progress.contains { $0.book == digest }
    }

    mutating func remember(_ text: String) {
        guard !privateReading else { return }
        storage.searches = searchHistory(entries: storage.searches, add: text, remove: nil, clear: false)
    }

    mutating func forget(_ text: String?) {
        storage.searches = searchHistory(entries: storage.searches, add: nil, remove: text, clear: text == nil)
    }

    mutating func choose(_ keys: [String]) { storage.targets = keys }

    func active(in keys: [String], defaultKey: String, selection: [String]? = nil) -> [String] {
        if let targets = selection ?? storage.targets { return searchSources(available: keys, selected: targets) }
        if keys.contains(defaultKey) { return [defaultKey] }
        return Array(keys.prefix(1))
    }

    mutating func record(_ identity: BrowseIdentity, chapter: BrowseChapter, page: Int,
                         total: Int = 0, title: String = "") {
        let point = Position(book: identity.digest, chapter: Data(positionHex: chapter.positionKey)!,
                             page: ReaderPage.clamped(page, count: Int(Int32.max)), total: total,
                             order: ReaderPage.stamp)
        apply([point], privateMode: privateReading)
        if !privateReading { rememberTitle(identity, title: title) }
    }

    func chapterPages(in detail: BrowseDetail, fullCatalog: Bool = true) -> [Int?] {
        let digest = detail.book.identity.digest
        let marks = storage.progress.filter { $0.book == digest }
        let indices = readerChapterMarks(chapters: detail.chapters.map(\.reader),
                                         keys: marks.map { $0.chapter.lowercaseHex }, complete: fullCatalog)
        return indices.map { $0 < 0 ? nil : marks[Int($0)].page }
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
