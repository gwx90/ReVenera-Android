import Foundation
#if os(macOS)
import Observation
#endif

/// One workspace per process. Only the committed arrangement is shared across windows.
#if os(macOS)
@Observable
#endif
final class MacWorkspace {
    let initial: HomeSession
    var layout: MacLayoutStore
    let readOnlyReason: String?

    init(library: HomeLibrary, file: URL?) throws {
        initial = try HomeSession(library: library, restoring: nil)
        do {
            layout = try MacLayoutStore(library: library, file: file)
            readOnlyReason = nil
        } catch {
            // A newer or unreadable saved layout must not be replaced on launch.
            layout = try MacLayoutStore(library: library)
            readOnlyReason = "无法读取已存布局，暂用默认布局浏览。原文件已保留。"
        }
    }
}

enum ShelfSelection: Hashable {
    case home
    case panel(String)
    case book(Book.ID)
}

struct ChartBook: Identifiable {
    let panel: String
    let book: Book
    var id: Book.ID { book.id }
}

/// SceneStorage contains identifiers only. HomeSession verifies each restored command
/// against the chosen scenario; the window additionally checks local module visibility.
#if os(macOS)
@Observable
#endif
final class ShelfWindow: LayoutEditing {
    let workspace: MacWorkspace
    private(set) var session: HomeSession
    private var filter: String?
    var draft: MacLayoutDraft?
    var problem: String?
    var editorProblem: String?
    var choosingFile = false
    #if DEBUG
    var reviewDark = false
    #endif

    init(workspace: MacWorkspace) {
        self.workspace = workspace
        session = workspace.initial
    }

    var panels: [Panel] { workspace.layout.current.panels(session.panels) }
    var visible: [Panel] { panels.filter { filter == nil || $0.id == filter } }
    var destination: HomeSession.Destination? {
        guard let id = session.location.selection?.instanceId,
              panels.contains(where: { $0.id == id }) else { return nil }
        return session.destination
    }

    var charts: [ChartBook] {
        var seen = Set<Book.ID>()
        return panels.flatMap { panel in
            panel.items.compactMap { book -> ChartBook? in
                guard book.rank != nil, seen.insert(book.id).inserted else { return nil }
                return ChartBook(panel: panel.id, book: book)
            }
        }
    }

    var resumeTarget: ChartBook? {
        for panel in panels {
            if let book = panel.items.first(where: { $0.progress != nil }) {
                return ChartBook(panel: panel.id, book: book)
            }
        }
        return nil
    }

    var selection: ShelfSelection {
        if let book = destination?.book {
            if book.progress == nil { return .book(book.id) }
            if let id = session.location.selection?.instanceId { return .panel(id) }
        }
        return filter.map(ShelfSelection.panel) ?? .home
    }

    var canGoBack: Bool { session.destination != nil || filter != nil }

    private struct Location: Codable {
        let home: HomeLocation
        let filter: String?
    }
    var snapshot: Data? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try? encoder.encode(Location(home: session.location, filter: filter))
    }

    func restore(_ data: Data?) {
        guard let data, let saved = try? JSONDecoder().decode(Location.self, from: data),
              let home = try? JSONEncoder().encode(saved.home),
              let restored = try? HomeSession(library: session.library, restoring: home) else { return }
        session = restored
        filter = restored.scenarioID == saved.home.scenarioID ? saved.filter : nil
        reconcile()
    }

    func reconcile() {
        let ids = panels.map(\.id)
        if let filter, !ids.contains(filter) { self.filter = nil }
        if let id = session.location.selection?.instanceId, !ids.contains(id) { session.close() }
    }

    func choose(_ scenario: String) {
        do {
            try session.select(scenario)
            filter = nil
        } catch { problem = "无法切换到此场景。" }
    }

    func select(_ item: ShelfSelection) {
        switch item {
        case .home:
            session.close()
            filter = nil
        case .panel(let id):
            guard panels.contains(where: { $0.id == id }) else { return }
            session.close()
            filter = id
        case .book(let id):
            if let entry = charts.first(where: { $0.id == id }) { open(entry.panel, entry.book) }
        }
    }

    func resume() {
        if let item = resumeTarget { open(item.panel, item.book) }
    }

    func open(_ id: String, _ book: Book) {
        guard panels.contains(where: { $0.id == id && $0.items.contains(book) }) else { return }
        do {
            try session.open(instanceId: id, sourceKey: book.sourceKey, comicId: book.comicId)
        } catch { problem = "这项内容已不可用，请重新选择。" }
    }

    func back() {
        if session.destination != nil { session.close() }
        else { filter = nil }
    }

    var store: MacLayoutStore {
        get { workspace.layout }
        set { workspace.layout = newValue }
    }
    var layoutWarning: String? { workspace.readOnlyReason }
    func didSave() { reconcile() }
}

protocol LayoutEditing: AnyObject {
    var store: MacLayoutStore { get set }
    var layoutWarning: String? { get }
    var draft: MacLayoutDraft? { get set }
    var problem: String? { get set }
    var editorProblem: String? { get set }
    var choosingFile: Bool { get set }
    func didSave()
}

extension LayoutEditing {
    var busy: Bool { choosingFile || draft != nil }
    var canEdit: Bool { !busy && layoutWarning == nil }

    var isStale: Bool {
        guard let draft else { return false }
        return draft.revision != store.current.revision
    }

    func edit() {
        guard canEdit else { return }
        editorProblem = nil
        draft = store.current
    }

    func preview(_ data: Data) throws {
        guard canEdit else { return }
        draft = try store.importDraft(data)
        editorProblem = nil
    }

    func reload() {
        do {
            try store.reload()
            draft = store.current
            editorProblem = nil
        } catch { editorProblem = error.localizedDescription }
    }

    func save() {
        guard let draft, layoutWarning == nil else { return }
        do {
            try store.save(draft)
            self.draft = nil
            editorProblem = nil
            didSave()
        } catch { editorProblem = error.localizedDescription }
    }
}
