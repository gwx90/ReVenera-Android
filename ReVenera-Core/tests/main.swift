import Foundation
import ReVeneraCore

struct Fixture: Decodable {
    struct Entry: Decodable {
        let id: String
        let hiddenByDefault: Bool
    }
    struct Config: Decodable {
        let schemaVersion: Int32
        let orderedIds, hiddenIds: [String]
        let isCustomized: Bool
    }
    struct Expected: Decodable {
        let order, hidden, visibleIds, addableIds: [String]
        let canSave: Bool
    }
    struct Failure: Decodable, Equatable {
        let kind: String
        let index: Int32
        let id: String
    }
    let name: String
    let entries: [Entry]
    let config: Config?
    let expected: Expected?
    let error: Failure?
}

let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let cases = try JSONDecoder().decode([Fixture].self, from: data)
precondition(!cases.isEmpty)
for fixture in cases {
    let entries = fixture.entries.map { LayoutEntry(id: $0.id, hiddenByDefault: $0.hiddenByDefault) }
    let config = fixture.config.map {
        LayoutConfig(schemaVersion: $0.schemaVersion, orderedIds: $0.orderedIds,
                     hiddenIds: $0.hiddenIds, isCustomized: $0.isCustomized)
    }
    do {
        let actual = try resolveLayout(entries: entries, config: config)
        guard let e = fixture.expected, fixture.error == nil else { fatalError(fixture.name) }
        precondition(actual == ResolvedLayout(order: e.order, hidden: e.hidden, visibleIds: e.visibleIds,
                                             addableIds: e.addableIds, canSave: e.canSave), fixture.name)
    } catch let error as LayoutError {
        let actual: Fixture.Failure
        switch error {
        case .InvalidId(let index, let id):
            actual = Fixture.Failure(kind: "InvalidId", index: index, id: id)
        case .DuplicateId(let index, let id):
            actual = Fixture.Failure(kind: "DuplicateId", index: index, id: id)
        @unknown default:
            fatalError("Unexpected layout error in \(fixture.name)")
        }
        precondition(fixture.expected == nil && actual == fixture.error, fixture.name)
    }
}
print("Swift: \(cases.count) shared layout cases passed")

struct LocalComic: Decodable {
    struct Page: Decodable {
        let key, group, chapter: String
    }
    let pages: [Page]
    let resume: Int
    let missing: Bool
}

let bookPath = "../protocol/reading/chapters.cbz"
let key = "卷二/第10话/2.png"
let directory = try comicIndex(path: bookPath, verify: true, savedKey: key, fallback: 0)
let book = try JSONDecoder().decode(LocalComic.self, from: Data(directory.utf8))
precondition(book.pages.count == 4 && book.resume == 2 && !book.missing)
let page = book.pages[book.resume]
precondition(page.group == "卷二" && page.chapter == "第10话" && page.key == key)
let png = try comicPage(path: bookPath, key: page.key)
precondition(png.starts(with: [137, 80, 78, 71, 13, 10, 26, 10]))
print("Swift: reopened grouped comic at page 3")

// Verify the same seeded candidates as Android through the generated binding.
let a = RuleBookKey(sourceKey: "a", id: "1")
let b = RuleBookKey(sourceKey: "b", id: "1")
let held = RuleBookKey(sourceKey: "a", id: "keep")
let wave = [a, b, RuleBookKey(sourceKey: "b", id: "2"), RuleBookKey(sourceKey: "a", id: "2"),
            a, RuleBookKey(sourceKey: "a", id: "3"), held, RuleBookKey(sourceKey: "off", id: "2")]
let candidates = dailyCandidates(wave: wave, selected: [held], allowed: ["a", "b"], seed: 42)
precondition(candidates == [4, 3, 2, 5, 1])
let books = candidates.map { RuleComic(key: wave[Int($0)], title: "书", subtitle: "", description: "", tags: []) }
let eligible = dailyEligible(books: books, allowed: ["a", "b"], blocked: [], previous: [a])
let ordered = eligible.map { books[Int($0)].key }
let picks = dailyPicks(ordered: ordered, read: [wave[3]], downloaded: [wave[2]])
precondition(picks.map { ordered[Int($0)] } == [wave[5], b, a])
precondition(!searchHasMore(cursorPaged: true, next: nil, page: 1, maxPage: 2, hasItems: true))
let chapters = [RuleChapter(id: "007", ep: 1, group: 1), RuleChapter(id: "007", ep: 1, group: 2)]
precondition(locateChapter(chapters: chapters, id: "007", ep: 1, group: 2) == 1)
precondition(locateChapter(chapters: chapters, id: "007", ep: 1, group: nil) == nil)
print("Swift: seeded recommendations, paging and grouped chapter resolution passed")
