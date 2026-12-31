import AppKit
import PDFKit
import SwiftUI

@Observable
final class PersonalLayout {
    static let slots = ["local.shortcuts", "local.recent"]
    static let names = ["local.shortcuts": "快捷入口", "local.recent": "最近阅读"]
    var store: MacLayoutStore
    let warning: String?

    init(file: URL?) {
        do {
            store = try MacLayoutStore(defaults: Self.slots, file: file)
            warning = nil
        } catch {
            // An in-memory store never opens a file.
            store = MacLayoutStore(inMemory: Self.slots)
            warning = "无法读取已存布局，暂用默认布局。原文件已保留。"
        }
    }
}

@Observable
final class PersonalEditor: LayoutEditing {
    let layout: PersonalLayout
    var store: MacLayoutStore {
        get { layout.store }
        set { layout.store = newValue }
    }
    var layoutWarning: String? { layout.warning }
    var draft: MacLayoutDraft?
    var problem: String?
    var editorProblem: String?
    var choosingFile = false

    init(_ layout: PersonalLayout) { self.layout = layout }
    func didSave() {}
}

enum MacSection: String, CaseIterable, Codable {
    case home, favorites, explore, categories, local, history, updates, pictures, sources

    var label: (String, String) {
        if let tab = ReaderTab(rawValue: rawValue) { return (tab.title, tab.icon) }
        if let link = ShelfLink(rawValue: rawValue) { return (link.title, link.icon) }
        return (rawValue, "books.vertical")
    }
}

struct MacLocation: Codable, Equatable {
    var section: MacSection = .home
    var origin: String?
    var query = ""
    var title: TitleID?
}

@MainActor @Observable
final class MacReader {
    let library: ReaderLibrary
    let editor: PersonalEditor
    let defaults: UserDefaults
    var location = MacLocation()
    var columns = NavigationSplitViewVisibility.all
    var document: PDFDocument?
    var find = false
    var page = 0
    private var previousColumns = NavigationSplitViewVisibility.all
    #if DEBUG
    var reviewDark = false
    #endif

    init(_ library: ReaderLibrary, layout: PersonalLayout, defaults: UserDefaults) {
        self.library = library
        editor = PersonalEditor(layout)
        self.defaults = defaults
    }

    var current: ShelfTitle? { location.title.flatMap(library.book) }
    var canGoBack: Bool { location != MacLocation() || document != nil }
    var heading: String {
        current?.name ?? (location.query.isEmpty ? location.origin ?? location.section.label.0 : "搜索结果")
    }

    func select(_ section: MacSection) {
        closeReader()
        find = false
        location = MacLocation(section: section)
    }

    func search(_ text: String) {
        guard text != location.query else { return }
        closeReader()
        location.title = nil
        location.query = text
    }

    func back() {
        if document != nil { closeReader() }
        else if current != nil { location.title = nil }
        else if !location.query.isEmpty { location.query = "" }
        else if location.origin != nil { location.origin = nil }
        else { select(.home) }
    }

    func show(_ book: ShelfTitle) {
        closeReader()
        find = false
        location.title = book.id
    }

    private var positionKey: String? { current?.file.map { "pdf.page." + $0.lastPathComponent } }

    func lastPage(_ book: ShelfTitle) -> Int {
        guard let file = book.file else { return 0 }
        return max(0, defaults.integer(forKey: "pdf.page." + file.lastPathComponent))
    }

    func read(_ book: ShelfTitle) {
        guard let file = book.file, let pdf = PDFDocument(url: file), !pdf.isLocked, pdf.pageCount > 0 else {
            editor.problem = "无法打开这本漫画。请检查文件是否完整，或重新导入。"
            return
        }
        show(book)
        page = min(lastPage(book), pdf.pageCount - 1)
        document = pdf
        library.record(book.id)
        previousColumns = columns
        columns = .detailOnly
    }

    func go(to index: Int) {
        guard let document, (0..<document.pageCount).contains(index), let positionKey else { return }
        page = index
        defaults.set(index, forKey: positionKey)
    }

    private func closeReader() {
        guard document != nil else { return }
        document = nil
        columns = previousColumns
    }

    func importBook() {
        guard !editor.busy, let window = NSApp.keyWindow else { return }
        let panel = NSOpenPanel()
        #if DEBUG
        if ReaderReview.enabled { ReaderReview.panel = panel }
        #endif
        panel.title = "打开漫画"
        panel.message = "将 PDF 副本保存到本地书库，原文件保留在原位置。"
        panel.allowedContentTypes = [.pdf]
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        editor.choosingFile = true
        panel.beginSheetModal(for: window) { response in
            guard response == .OK, let url = panel.url else {
                self.editor.choosingFile = false
                return
            }
            Task { @MainActor in
                defer {
                    url.stopAccessingSecurityScopedResource()
                    self.editor.choosingFile = false
                }
                do {
                    let id = try await self.library.importPDF(url)
                    if let book = self.library.book(id) { self.read(book) }
                } catch let error as CocoaError where error.code == .fileWriteFileExists {
                    self.editor.problem = "书库中已有同名漫画。请在本地漫画中打开，或更名后再导入。"
                } catch {
                    self.editor.problem = "无法导入。请确认 PDF 未加密、未损坏且允许读取。"
                }
            }
        }
    }
}
