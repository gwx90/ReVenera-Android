import Foundation

// Keep the same navigation and restoration checks runnable without a simulator.
let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let library = try HomeLibrary(directory: directory)
var home = try HomeSession(library: library, restoring: Data("broken".utf8))
precondition(home.scenarioID == "home" && home.destination == nil)
try home.open(instanceId: "local.read", sourceKey: "source_a", comicId: "42")
let saved = try JSONEncoder().encode(home.location)
let restored = try HomeSession(library: library, restoring: saved)
let target = restored.destination
precondition(target?.book.title == "远行" && target?.command.action == "resume")
precondition(target?.command.chapterId == "ep12" && target?.command.chapterGroup == 2)
precondition(target?.command.episode == 12 && target?.command.page == 38)

try home.select("same-id")
precondition(home.destination == nil)
for (slot, source, title) in [("local.weekly_a", "source_a", "远行"), ("local.weekly_b", "source_b", "山间来信")] {
    try home.open(instanceId: slot, sourceKey: source, comicId: "42")
    let data = try JSONEncoder().encode(home.location)
    let secondWindow = try HomeSession(library: library, restoring: data)
    precondition(secondWindow.scenarioID == "same-id" && secondWindow.destination?.book.title == title)
    precondition(secondWindow.destination?.command.action == "open-details")
    precondition(secondWindow.destination?.command.sourceKey == source)
    home.close()
    precondition(home.destination == nil && secondWindow.destination != nil && restored.destination == target)
}

let stale = HomeLocation(scenarioID: "denied", selection: restored.location.selection)
let denied = try HomeSession(library: library, restoring: JSONEncoder().encode(stale))
precondition(denied.scenarioID == "denied" && denied.destination == nil && denied.location.selection == nil)
let obsolete = HomeLocation(scenarioID: "unknown", selection: restored.location.selection)
let fallback = try HomeSession(library: library, restoring: JSONEncoder().encode(obsolete))
precondition(fallback.scenarioID == "home" && fallback.destination == nil)

var opened = 0
for scenario in library.scenarios {
    try home.select(scenario.id)
    for panel in home.panels {
        for book in panel.items {
            try home.open(instanceId: panel.id, sourceKey: book.sourceKey, comicId: book.comicId)
            let savedLocation = try JSONEncoder().encode(home.location)
            let reopened = try HomeSession(library: library, restoring: savedLocation)
            precondition(reopened.location == home.location && reopened.destination == home.destination)
            precondition(reopened.destination?.book == book)
            home.close()
            opened += 1
        }
    }
}
precondition(opened == 68)
print("Swift scene restoration passed for \(opened) targets, separate windows, denied and invalid state")
