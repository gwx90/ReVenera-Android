import Foundation
import ReVeneraCore

enum HomeError: Error {
    case invalidSample, unknownScenario, unavailable
}

struct ReadingProgress: Codable, Hashable {
    let chapterId: String
    let chapterGroup, episode, page, maxPage: Int
}

struct Book: Codable, Identifiable, Hashable {
    let sourceKey, comicId, title: String
    let cover: String?
    let rank: Int?
    let progress: ReadingProgress?

    var id: String { "\(sourceKey)/\(comicId)" }

    // C1 history includes an explicit null cover. Ranking rows can omit the field.
    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(sourceKey, forKey: .sourceKey)
        try c.encode(comicId, forKey: .comicId)
        try c.encode(title, forKey: .title)
        if progress != nil || cover != nil { try c.encode(cover, forKey: .cover) }
        try c.encodeIfPresent(progress, forKey: .progress)
        try c.encodeIfPresent(rank, forKey: .rank)
    }
}

struct Command: Codable, Hashable {
    let action, sourceKey, comicId: String
    let title, cover, chapterId: String?
    let chapterGroup, episode, page: Int?

    fileprivate init(_ book: Book) {
        sourceKey = book.sourceKey
        comicId = book.comicId
        action = book.progress == nil ? "open-details" : "resume"
        title = book.progress == nil ? book.title : nil
        cover = book.progress == nil ? book.cover : nil
        chapterId = book.progress?.chapterId
        chapterGroup = book.progress?.chapterGroup
        episode = book.progress?.episode
        page = book.progress?.page
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(action, forKey: .action)
        try c.encode(sourceKey, forKey: .sourceKey)
        try c.encode(comicId, forKey: .comicId)
        if action == "resume" {
            try c.encode(chapterId, forKey: .chapterId)
            try c.encode(chapterGroup, forKey: .chapterGroup)
            try c.encode(episode, forKey: .episode)
            try c.encode(page, forKey: .page)
        } else {
            try c.encode(title, forKey: .title)
            try c.encode(cover, forKey: .cover)
        }
    }
}

struct RankingQuery: Encodable {
    let action = "query-ranking"
    let sourceKey: String
    let filters: [String: [String]]
    let sort: [String: String]
}

struct Panel: Identifiable, Encodable {
    let instanceId: String
    let sourceKey, component, error: String?
    let query: RankingQuery?
    let items: [Book]

    var id: String { instanceId }
    var state: String { error != nil ? "error" : (items.isEmpty ? "empty" : "ready") }
    var commands: [Command] { items.map(Command.init) }

    private enum CodingKeys: CodingKey {
        case instanceId, sourceKey, component, state, error, query, items, commands
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(instanceId, forKey: .instanceId)
        if error != "future-layout" { try c.encode(sourceKey, forKey: .sourceKey) }
        try c.encodeIfPresent(component, forKey: .component)
        try c.encode(state, forKey: .state)
        try c.encode(error, forKey: .error)
        try c.encode(query, forKey: .query)
        try c.encode(items, forKey: .items)
        try c.encode(commands, forKey: .commands)
    }
}

private struct Manifest: Decodable {
    struct Provider: Decodable {
        let providerId, capability: String
        let actions: [String]
    }
    struct Component: Decodable {
        let componentId, capability: String
    }
    let pluginId, pluginVersion: String
    let hostApiVersion, manifestVersion: Int
    let providers: [Provider]
    let components: [Component]
    let optionalCapabilities: [String]?
}

private struct Grant: Decodable, Equatable {
    let pluginId, version, instanceId, providerId, name: String
    let sourceKey: String?
}

private struct Instance: Decodable {
    let instanceId, pluginId, providerId: String
    var componentId: String
    var sourceKey: String?
    var hidden: Bool
    let filters: [String: [String]]
    let sort: [String: String]
}

private struct Layout: Decodable {
    let layoutVersion: Int
    let instances: [Instance]
}

private typealias Charts = [String: [Book]]

private struct Host: Decodable {
    let history: [Book]
    let sources: [String: Charts]
    let grants: [Grant]
}

struct Scenario: Decodable, Identifiable {
    let id, label: String

    fileprivate struct Change: Decodable {
        let sourceKey, componentId: String?
        let hidden: Bool?
    }
    fileprivate let instances: [String: Change]?
    fileprivate let deny, unsupported: [String]?
    fileprivate let grant: [Grant]?
    fileprivate let history: [Book]?
    fileprivate let sources: [String: Charts?]?
    fileprivate let manifestVersion, layoutVersion: Int?
}

/// Immutable, bundled C1 data. All instance and grant overrides are scoped to a single replay.
struct HomeLibrary {
    let scenarios: [Scenario]
    private let layout: Layout
    private let host: Host
    private let reading, weekly: Manifest

    init(directory: URL) throws {
        func read<T: Decodable>(_ name: String) throws -> T {
            let data = try Data(contentsOf: directory.appendingPathComponent(name + ".json"))
            return try JSONDecoder().decode(T.self, from: data)
        }
        layout = try read("layout")
        host = try read("host")
        scenarios = try read("cases")
        reading = try read("continue-reading")
        weekly = try read("weekly-ranking")
        guard reading.pluginId != weekly.pluginId, scenarios.contains(where: { $0.id == "home" }),
              Set(scenarios.map(\.id)).count == scenarios.count else { throw HomeError.invalidSample }
    }

    func panels(for scenarioID: String) throws -> [Panel] {
        guard let scenario = scenarios.first(where: { $0.id == scenarioID }) else { throw HomeError.unknownScenario }
        guard (scenario.layoutVersion ?? layout.layoutVersion) == 2 else {
            return [Panel(instanceId: "host", sourceKey: nil, component: nil, error: "future-layout",
                          query: nil, items: [])]
        }
        var instances = layout.instances
        for index in instances.indices {
            let current = instances[index]
            guard let change = scenario.instances?[current.instanceId] else { continue }
            instances[index].componentId = change.componentId ?? current.componentId
            instances[index].sourceKey = change.sourceKey ?? current.sourceKey
            instances[index].hidden = change.hidden ?? current.hidden
        }

        // The v2 layout contains per-instance settings. The shared core receives only slot IDs and visibility.
        let entries = instances.map { LayoutEntry(id: $0.instanceId, hiddenByDefault: $0.hidden) }
        let resolved = try resolveLayout(entries: entries, config: nil)
        return try resolved.visibleIds.map { id in
            guard let instance = instances.first(where: { $0.instanceId == id }) else { throw HomeError.invalidSample }
            return try panel(instance, scenario)
        }
    }

    /// Resolve a tap or restored destination using the current scene, never a saved title or page.
    func command(for scenarioID: String, instanceId: String, sourceKey: String, comicId: String) throws -> Command {
        let panels = try panels(for: scenarioID)
        guard let visible = panels.first(where: { $0.instanceId == instanceId }),
              let book = visible.items.first(where: { $0.sourceKey == sourceKey && $0.comicId == comicId })
        else { throw HomeError.unavailable }
        return Command(book)
    }

    private func panel(_ slot: Instance, _ scenario: Scenario) throws -> Panel {
        func result(_ error: String? = nil, component: String? = nil, query: RankingQuery? = nil,
                    items: [Book] = []) -> Panel {
            Panel(instanceId: slot.instanceId, sourceKey: slot.sourceKey, component: component,
                  error: error, query: query, items: items)
        }
        guard let manifest = [reading, weekly].first(where: { $0.pluginId == slot.pluginId }) else {
            throw HomeError.invalidSample
        }
        let revision = slot.pluginId == weekly.pluginId ? scenario.manifestVersion : nil
        guard (revision ?? manifest.manifestVersion) == 1, manifest.hostApiVersion == 1 else {
            return result("future-manifest")
        }
        guard let provider = manifest.providers.first(where: { $0.providerId == slot.providerId }),
              let view = manifest.components.first(where: { $0.componentId == slot.componentId }) else {
            throw HomeError.invalidSample
        }
        let component: String
        switch (provider.capability, view.capability) {
        case ("data.recent-reading", "view.continue-reading"): component = "ContinueReading"
        case ("data.source-ranking", "view.ranked-list"): component = "RankedList"
        case ("data.source-ranking", "view.comic-grid"):
            if scenario.unsupported?.contains(view.capability) == true {
                guard manifest.optionalCapabilities?.contains(view.capability) == true else { throw HomeError.invalidSample }
                component = "ComicList"
            } else {
                component = "ComicGrid"
            }
        default: throw HomeError.invalidSample
        }
        let recent = provider.capability == "data.recent-reading"
        let grant = Grant(pluginId: slot.pluginId, version: manifest.pluginVersion, instanceId: slot.instanceId,
                          providerId: slot.providerId, name: recent ? "history.read" : "ranking.query",
                          sourceKey: slot.sourceKey)
        guard scenario.deny?.contains(slot.instanceId) != true,
              host.grants.contains(grant) || scenario.grant?.contains(grant) == true else {
            return result("denied", component: component)
        }

        if recent {
            guard provider.actions.contains("resume") else { throw HomeError.invalidSample }
            let books = try validated(scenario.history ?? host.history, source: nil)
            return result(component: component, items: books)
        }
        guard provider.actions.contains("query-ranking"), provider.actions.contains("open-details"),
              let key = slot.sourceKey, slot.filters["period"] == ["week"] else { throw HomeError.invalidSample }
        // A present null override removes the source. It must not fall back to the original catalog.
        var sources = host.sources
        for (source, charts) in scenario.sources ?? [:] { sources[source] = charts }
        guard let charts = sources[key] else { return result("missing-source", component: component) }
        guard let books = charts["week"] else { return result("no-week", component: component) }
        let query = RankingQuery(sourceKey: key, filters: slot.filters, sort: slot.sort)
        return result(component: component, query: query, items: try validated(books, source: key))
    }

    private func validated(_ books: [Book], source: String?) throws -> [Book] {
        var seen = Set<Book.ID>()
        for book in books {
            guard !book.sourceKey.isEmpty, !book.comicId.isEmpty, seen.insert(book.id).inserted else {
                throw HomeError.invalidSample
            }
            if let source {
                guard book.sourceKey == source, book.progress == nil, let rank = book.rank, rank > 0 else {
                    throw HomeError.invalidSample
                }
            } else {
                guard let p = book.progress, p.chapterGroup > 0, p.episode > 0, p.page > 0, p.page <= p.maxPage else {
                    throw HomeError.invalidSample
                }
            }
        }
        return books
    }
}
