import Foundation

let library = try HomeLibrary(directory: URL(fileURLWithPath: CommandLine.arguments[1]))
let workspace = try MacWorkspace(library: library, file: nil)
let first = ShelfWindow(workspace: workspace)
let second = ShelfWindow(workspace: workspace)
let a = "local.weekly_a", b = "local.weekly_b"
first.choose("same-id")
first.select(.panel(b))
first.open(b, first.visible[0].items[0])
second.resume()
precondition(first.destination?.book.title == "山间来信")
precondition(second.destination?.command.page == 38)
let saved = first.snapshot
let reopened = ShelfWindow(workspace: workspace)
reopened.restore(saved)
precondition(reopened.destination == first.destination)
reopened.back()
precondition(reopened.selection == .panel(b))
reopened.back()
precondition(reopened.selection == .home)

// The selection belongs to a window, not its column count or the shared module order.
for width in [1100, 420, 764, 320, 1200] {
    _ = ReadingLayout(width: CGFloat(width), largeText: false)
    precondition(first.selection == .book("source_b/42"))
    precondition(second.selection == .panel("local.read"))
}
first.edit()
second.edit()
first.draft?.move(b, by: -2)
second.draft?.setHidden(true, for: b)
first.save()
precondition(first.draft == nil && second.isStale)
precondition(first.destination?.book.title == "山间来信")
second.save()
precondition(second.draft != nil && second.isStale && !workspace.layout.current.hidden.contains(b))
second.reload()
precondition(second.draft == workspace.layout.current)
second.draft?.setHidden(true, for: b)
second.save()
first.reconcile()
precondition(first.selection == .home && first.destination == nil)
let stale = ShelfWindow(workspace: workspace)
stale.restore(saved)
precondition(stale.selection == .home && stale.destination == nil)
first.open(b, second.session.panels.last!.items.first!)
precondition(first.destination == nil)
first.choose("denied")
precondition(first.charts.isEmpty && first.resumeTarget == nil)
second.choose("grant-source")
precondition(second.charts.count == 4 && second.charts.first?.id == "source_b/42")
first.edit()
first.draft?.reset()
first.save()
second.reconcile()
precondition(second.charts.count == 4)
second.choose("hide-one")
precondition(second.panels.map(\.id) == ["local.read", b])
second.select(.panel(a))
precondition(second.selection == .home)
first.choose("home")
for scenario in library.scenarios {
    first.choose(scenario.id)
    let actual = first.panels
    let expected = try library.panels(for: scenario.id)
    precondition(actual.map(\.id) == expected.map(\.id))
    for panel in actual {
        for book in panel.items {
            first.open(panel.id, book)
            precondition(first.destination?.book == book)
            first.back()
        }
    }
}
print("Mac windows: 13 scenarios, independent selection, restoration, conflict and hidden routes passed")
