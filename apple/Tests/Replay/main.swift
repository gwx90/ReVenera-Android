import Foundation

private struct Results: Encodable {
    let suiteVersion = 1
    var cases: [String: [Panel]] = [:]
}

private struct Failure: Error, CustomStringConvertible {
    let description: String
    init(_ reason: String) { description = reason }
}

private func replay(_ library: HomeLibrary) throws -> Results {
    var results = Results()
    for scenario in library.scenarios {
        let panels = try library.panels(for: scenario.id)
        for panel in panels {
            let clicks = try panel.items.map { book in
                try library.command(for: scenario.id, instanceId: panel.instanceId,
                                    sourceKey: book.sourceKey, comicId: book.comicId)
            }
            guard clicks == panel.commands else {
                throw Failure("Unexpected click order in \(scenario.id)/\(panel.instanceId)")
            }
        }
        results.cases[scenario.id] = panels
    }

    // Replay saved destinations against a changed layout. Stale cards must not navigate.
    for (scenario, slot, source) in [
        ("same-id", "local.weekly_a", "source_b"),
        ("hide-one", "local.weekly_a", "source_a"),
        ("change-source", "local.weekly_a", "source_b"),
        ("grant-source", "local.weekly_a", "source_a"),
        ("denied", "local.read", "source_a"),
        ("empty", "local.read", "source_a"),
        ("future-manifest", "local.weekly_a", "source_a"),
        ("future-layout", "local.read", "source_a")
    ] {
        do {
            _ = try library.command(for: scenario, instanceId: slot, sourceKey: source, comicId: "42")
            throw Failure("Unavailable book opened in \(scenario)/\(slot)")
        } catch HomeError.unavailable {}
    }
    return results
}

do {
    guard CommandLine.arguments.count == 2 else { throw Failure("Usage: replay <samples-directory>") }
    let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
    let results = try replay(HomeLibrary(directory: directory))
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys]
    FileHandle.standardOutput.write(try encoder.encode(results))
} catch {
    FileHandle.standardError.write(Data("Replay failed: \(error)\n".utf8))
    exit(1)
}
