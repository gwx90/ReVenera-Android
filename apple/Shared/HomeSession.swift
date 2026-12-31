import Foundation

/// Scene-local identifiers only. Rebuild book data, grants and progress from the active fixtures.
struct HomeLocation: Codable, Equatable {
    struct Selection: Codable, Equatable {
        let instanceId, sourceKey, comicId: String
    }

    let scenarioID: String
    var selection: Selection?
}

struct HomeSession {
    struct Destination: Equatable {
        let book: Book
        let command: Command
    }

    let library: HomeLibrary
    private(set) var panels: [Panel]
    private(set) var location: HomeLocation
    private(set) var destination: Destination?
    var scenarioID: String { location.scenarioID }

    init(library: HomeLibrary, restoring data: Data? = nil) throws {
        self.library = library
        let saved = data.flatMap { try? JSONDecoder().decode(HomeLocation.self, from: $0) }
        let scenario = library.scenarios.first { $0.id == saved?.scenarioID }?.id ?? "home"
        panels = try library.panels(for: scenario)
        location = HomeLocation(scenarioID: scenario)
        if scenario == saved?.scenarioID, let target = saved?.selection {
            // An obsolete or no longer permitted target leaves the restored home visible.
            do {
                try open(instanceId: target.instanceId, sourceKey: target.sourceKey, comicId: target.comicId)
            } catch HomeError.unavailable {
                close()
            }
        }
    }

    mutating func select(_ id: String) throws {
        panels = try library.panels(for: id)
        location = HomeLocation(scenarioID: id)
        destination = nil
    }

    mutating func open(instanceId: String, sourceKey: String, comicId: String) throws {
        let command = try library.command(for: scenarioID, instanceId: instanceId,
                                          sourceKey: sourceKey, comicId: comicId)
        guard let panel = panels.first(where: { $0.instanceId == instanceId }),
              let book = panel.items.first(where: { $0.sourceKey == sourceKey && $0.comicId == comicId })
        else { throw HomeError.unavailable }
        location.selection = .init(instanceId: instanceId, sourceKey: sourceKey, comicId: comicId)
        destination = Destination(book: book, command: command)
    }

    mutating func close() {
        location.selection = nil
        destination = nil
    }
}
