import AppKit
import UniformTypeIdentifiers
import PDFKit
import SwiftUI

@Observable
final class PersonalLayout {
    static let slots = MacLayoutDraft.personalIDs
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
    case home, favorites, explore, categories, local, history, updates, pictures, downloads, sources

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
    var archive: ShelfTitle?
    var marked: PageMark?
    var onlineReading: SavedLaunch?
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
        if document != nil || archive != nil { closeReader() }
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

    var latest: HistoryItem? { SavedStore.shared.history(in: library).first }

    func resume() {
        guard let latest else { return }
        if let title = latest.local { read(title) }
        else if let launch = latest.launch { onlineReading = launch }
        else { select(.history) }
    }

    func lastPage(_ book: ShelfTitle) -> Int { library.lastPage(book) }

    func read(_ book: ShelfTitle, start: PageMark? = nil) {
        if book.isArchive {
            show(book)
            previousColumns = columns
            columns = .detailOnly
            marked = start
            archive = book
            return
        }
        guard let file = book.file, let pdf = PDFDocument(url: file), !pdf.isLocked, pdf.pageCount > 0 else {
            editor.problem = "无法打开这本漫画。请检查文件是否完整，或重新导入。"
            return
        }
        show(book)
        page = ReaderPage.clamped(start?.page ?? lastPage(book), count: pdf.pageCount)
        document = pdf
        library.rememberPage(page, count: pdf.pageCount, in: book)
        library.record(book.id)
        previousColumns = columns
        columns = .detailOnly
    }

    func target(_ offset: Int) -> Int? {
        ReaderPage.step(from: page, count: document?.pageCount ?? 0, by: offset)
    }

    func go(to index: Int) {
        guard let document, (0..<document.pageCount).contains(index), let current else { return }
        page = index
        library.rememberPage(index, count: document.pageCount, in: current)
    }

    private func closeReader() {
        guard document != nil || archive != nil else { return }
        archive = nil
        marked = nil
        document = nil
        columns = previousColumns
    }

    func importBook() { selectFiles(folder: false) }
    func importFolder() { selectFiles(folder: true) }

    private func selectFiles(folder: Bool) {
        guard !editor.busy, let window = NSApp.keyWindow else { return }
        let panel = NSOpenPanel()
        #if DEBUG
        if ReaderReview.enabled { ReaderReview.panel = panel }
        #endif
        panel.title = folder ? "导入图片文件夹" : "打开漫画"
        panel.message = folder ? "将所选目录及子目录中的图片按章节导入为一本 CBZ，保留所有原件。"
                               : "支持 PDF、ZIP、CBZ、7Z 和 CB7。只保存副本，原件保留在原位置。"
        panel.allowedContentTypes = folder ? [.folder] : ComicFile.types
        panel.canChooseFiles = !folder
        panel.canChooseDirectories = folder
        panel.allowsMultipleSelection = !folder
        editor.choosingFile = true
        panel.beginSheetModal(for: window) { response in
            guard response == .OK, !panel.urls.isEmpty else {
                self.editor.choosingFile = false
                return
            }
            let urls = panel.urls
            Task { @MainActor in
                defer {
                    for url in urls { url.stopAccessingSecurityScopedResource() }
                    self.editor.choosingFile = false
                }
                let outcome = await self.library.importBooks(urls, folder: folder)
                if outcome.added.count == 1, let id = outcome.added.first, let book = self.library.book(id) {
                    self.read(book)
                } else if !outcome.added.isEmpty { self.select(.local) }
                self.editor.problem = outcome.error
            }
        }
    }
}
