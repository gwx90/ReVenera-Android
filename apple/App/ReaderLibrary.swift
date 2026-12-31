import Foundation
import PDFKit
import SwiftUI

struct ShelfTitle: Identifiable, Hashable {
    let id: TitleID
    let name: String
    let file: URL?

    var origin: String { file == nil ? sourceName(id.source) : "本地漫画" }
}

private struct LibraryPreferences: Codable {
    var favorites = Set<TitleID>()
    var history = [TitleID]()
    var shortcuts = true
    var recent = true
}

/// All windows share the library. C1 and navigation fixtures never read or write the user's files.
@MainActor
final class ReaderLibrary: ObservableObject {
    private let preferencesKey = "reader.library.v1"
    private let directory: URL?
    private let defaults: UserDefaults?
    @Published private var preferences = LibraryPreferences() {
        didSet {
            if let data = try? JSONEncoder().encode(preferences) { defaults?.set(data, forKey: preferencesKey) }
        }
    }
    @Published private(set) var books: [ShelfTitle] = []
    @Published var disabledSources = Set<String>()
    let isDemo: Bool

    init(directory: URL? = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first?.appendingPathComponent("LocalPDF", isDirectory: true), defaults: UserDefaults = .standard) {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-homeSamples") {
            self.directory = nil
            self.defaults = nil
            isDemo = false
            return
        }
        if ProcessInfo.processInfo.arguments.contains("-navigationDemo") {
            self.directory = nil
            self.defaults = nil
            isDemo = true
            if let url = Bundle.main.url(forResource: "HomeSamples", withExtension: nil),
               let panels = try? HomeLibrary(directory: url).panels(for: "home") {
                books = panels.filter { $0.sourceKey != nil }.flatMap(\.items).map {
                    ShelfTitle(id: TitleID(source: $0.sourceKey, comic: $0.comicId), name: $0.title, file: nil)
                }
            }
            return
        }
        #endif
        isDemo = false
        self.defaults = defaults
        self.directory = directory
        if let data = defaults.data(forKey: preferencesKey),
           let stored = try? JSONDecoder().decode(LibraryPreferences.self, from: data) {
            preferences = stored
        }
        if let directory, let files = try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: nil, options: .skipsHiddenFiles
        ) {
            books = files.filter { $0.pathExtension.lowercased() == "pdf" }
                .map(Self.local).sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        }
    }

    private static func local(_ url: URL) -> ShelfTitle {
        ShelfTitle(id: TitleID(source: "local", comic: url.lastPathComponent),
                   name: url.deletingPathExtension().lastPathComponent, file: url)
    }

    var visible: [ShelfTitle] { books.filter { !disabledSources.contains($0.id.source) } }
    var ids: Set<TitleID> { Set(visible.map(\.id)) }
    var recent: [ShelfTitle] { preferences.history.compactMap(book) }
    var favorites: [ShelfTitle] { visible.filter { isFavorite($0.id) } }
    var showsShortcuts: Bool { preferences.shortcuts }
    var showsRecent: Bool { preferences.recent }

    func book(_ id: TitleID) -> ShelfTitle? { visible.first { $0.id == id } }
    func isFavorite(_ id: TitleID) -> Bool { preferences.favorites.contains(id) }

    func toggleFavorite(_ id: TitleID) {
        if isFavorite(id) { preferences.favorites.remove(id) }
        else { preferences.favorites.insert(id) }
    }

    func record(_ id: TitleID) {
        preferences.history = [id] + preferences.history.filter { $0 != id }
    }

    // Both Apple readers store zero-based positions separately from list order.
    // Never persist a sample book, the original path, or a PDFKit "not found" value.
    func lastPage(_ book: ShelfTitle) -> Int {
        guard let file = book.file, let defaults else { return 0 }
        return max(0, defaults.integer(forKey: "pdf.page." + file.lastPathComponent))
    }

    func rememberPage(_ index: Int, count: Int, in book: ShelfTitle) {
        guard let file = book.file, let defaults, count > 0, (0..<count).contains(index),
              self.book(book.id)?.file == file, lastPage(book) != index else { return }
        defaults.set(index, forKey: "pdf.page." + file.lastPathComponent)
        objectWillChange.send()
    }

    func configure(shortcuts: Bool, recent: Bool) {
        preferences.shortcuts = shortcuts
        preferences.recent = recent
    }

    func importPDF(_ url: URL) async throws -> TitleID {
        guard let directory, url.isFileURL, !url.lastPathComponent.hasPrefix("."), url.pathExtension.lowercased() == "pdf" else {
            throw CocoaError(.fileReadUnsupportedScheme)
        }
        let destination = directory.appendingPathComponent(url.lastPathComponent)
        try await Task.detached(priority: .userInitiated) {
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            let manager = FileManager.default
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
            let staging = directory.appendingPathComponent("." + UUID().uuidString)
            defer { try? manager.removeItem(at: staging) }
            try manager.copyItem(at: url, to: staging)
            guard let pdf = PDFDocument(url: staging), !pdf.isLocked, pdf.pageCount > 0 else {
                throw CocoaError(.fileReadCorruptFile)
            }
            // Move inside the sandbox only after validation. Never replace an existing book.
            try manager.moveItem(at: staging, to: destination)
        }.value
        let item = Self.local(destination)
        books.insert(item, at: 0)
        return item.id
    }
}
