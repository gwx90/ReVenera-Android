import Foundation
import ImageIO
import PDFKit
import ReVeneraCore
import UniformTypeIdentifiers
import SwiftUI

struct ShelfTitle: Identifiable, Hashable {
    let id: TitleID
    let name: String
    let file: URL?

    var isArchive: Bool { file.map { $0.pathExtension.lowercased() != "pdf" } ?? false }
    var origin: String { file == nil ? sourceName(id.source) : "本地漫画" }
}

private struct LibraryPreferences: Codable {
    var favorites = Set<TitleID>()
    var history = [TitleID]()
    var shortcuts = true
    var recent = true
    var layout: LocalLayout?
    var opens: [TitleID: Int]?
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
            books = files.filter(ComicFile.supports)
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
    var layout: LocalLayout {
        if let saved = preferences.layout, saved.valid { return saved }
        return LocalLayout([LocalModule(.shortcuts, enabled: preferences.shortcuts),
                            LocalModule(.recent, enabled: preferences.recent)])
    }
    var showsShortcuts: Bool { layout.visible.contains { $0.kind == .shortcuts } }
    var showsRecent: Bool { layout.visible.contains { $0.kind == .recent } }

    func modules(_ value: LocalLayout) {
        if value.valid { preferences.layout = value }
    }

    func titles(in slot: LocalModule, day: Date, rotation: Int) -> [ShelfTitle] {
        guard slot.enabled, slot.authorized else { return [] }
        var items: [ShelfTitle]
        switch slot.collection {
        case .library: items = visible
        case .favorites: items = favorites
        case .history: items = recent
        }
        if slot.kind == .ranking {
            let counts = preferences.opens ?? [:]
            items.sort { counts[$0.id, default: 0] > counts[$1.id, default: 0] }
        } else if slot.kind == .daily {
            let read = Set(preferences.history)
            if slot.unreadOnly { items.removeAll { read.contains($0.id) } }
            guard !items.isEmpty else { return [] }
            items.sort { $0.id.comic < $1.id.comic }
            let ordinal = Calendar.current.ordinality(of: .day, in: .era, for: day) ?? 0
            let start = (ordinal + rotation) % items.count
            items = Array(items[start...] + items[..<start])
        }
        return Array(items.prefix(10))
    }

    func opens(_ id: TitleID) -> Int { preferences.opens?[id] ?? 0 }

    func count(for link: ShelfLink) -> Int {
        switch link {
        case .local: return visible.filter { $0.file != nil }.count
        case .history: return recent.count
        default: return 0
        }
    }

    func book(_ id: TitleID) -> ShelfTitle? { visible.first { $0.id == id } }
    func isFavorite(_ id: TitleID) -> Bool { preferences.favorites.contains(id) }

    func toggleFavorite(_ id: TitleID) {
        if isFavorite(id) { preferences.favorites.remove(id) }
        else { preferences.favorites.insert(id) }
    }

    func record(_ id: TitleID) {
        guard book(id) != nil else { return }
        var updated = preferences
        updated.history = [id] + updated.history.filter { $0 != id }
        if updated.opens == nil { updated.opens = [:] }
        updated.opens?[id, default: 0] += 1
        preferences = updated
    }

    // Both Apple readers store zero-based positions separately from list order.
    // Never persist a sample book, the original path, or a PDFKit "not found" value.
    func lastPage(_ book: ShelfTitle) -> Int {
        guard let file = book.file, let defaults else { return 0 }
        return max(0, defaults.integer(forKey: "pdf.page." + file.lastPathComponent))
    }

    func lastKey(_ book: ShelfTitle) -> String {
        guard let file = book.file else { return "" }
        return defaults?.string(forKey: "comic.key." + file.lastPathComponent) ?? ""
    }

    func progress(_ book: ShelfTitle) -> String {
        if let file = book.file, let label = defaults?.string(forKey: "comic.label." + file.lastPathComponent) {
            return label
        }
        return "第 \(lastPage(book) + 1) 页"
    }

    func rememberPage(_ index: Int, count: Int, in book: ShelfTitle, pageKey: String = "", label: String = "") {
        guard let file = book.file, let defaults, count > 0, (0..<count).contains(index),
              self.book(book.id)?.file == file,
              lastPage(book) != index || lastKey(book) != pageKey || (!label.isEmpty && label != progress(book)) else { return }
        if !pageKey.isEmpty {
            defaults.set(pageKey, forKey: "comic.key." + file.lastPathComponent)
            defaults.set(label, forKey: "comic.label." + file.lastPathComponent)
        }
        defaults.set(index, forKey: "pdf.page." + file.lastPathComponent)
        objectWillChange.send()
    }

    func configure(shortcuts: Bool, recent: Bool) {
        modules(LocalLayout([LocalModule(.shortcuts, enabled: shortcuts), LocalModule(.recent, enabled: recent)]))
    }

    func clearProgress(_ ids: Set<TitleID>) {
        for id in ids where id.source == "local" {
            for prefix in ["pdf.page.", "comic.key.", "comic.label."] {
                defaults?.removeObject(forKey: prefix + id.comic)
            }
        }
        var updated = preferences
        updated.history.removeAll(where: ids.contains)
        for id in ids { updated.opens?.removeValue(forKey: id) }
        preferences = updated
    }

    func removeCopy(_ title: ShelfTitle) throws {
        guard let directory, let file = title.file, book(title.id) == title,
              file == directory.appendingPathComponent(title.id.comic),
              file.deletingLastPathComponent().standardizedFileURL == directory.standardizedFileURL else {
            throw CocoaError(.fileWriteNoPermission)
        }
        do {
            guard try ComicFile.regular(file) else { throw CocoaError(.fileWriteNoPermission) }
            try FileManager.default.removeItem(at: file)
        } catch CocoaError.fileReadNoSuchFile, CocoaError.fileNoSuchFile {
            // A missing copy can still be removed from the shelf.
        }
        clearProgress([title.id])
        preferences.favorites.remove(title.id)
        books.removeAll { $0.id == title.id }
    }

    func importPDF(_ url: URL) async throws -> TitleID {
        guard url.pathExtension.lowercased() == "pdf" else { throw CocoaError(.fileReadUnsupportedScheme) }
        return try await importBook(url)
    }

    func importBook(_ url: URL) async throws -> TitleID {
        guard let directory, url.isFileURL, !url.lastPathComponent.hasPrefix("."),
              ComicFile.extensions.contains(url.pathExtension.lowercased()) else {
            throw CocoaError(.fileReadUnsupportedScheme)
        }
        let destination = directory.appendingPathComponent(url.lastPathComponent)
        try await Task.detached(priority: .userInitiated) {
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            guard try ComicFile.regular(url) else { throw CocoaError(.fileReadNoPermission) }
            let manager = FileManager.default
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
            if manager.fileExists(atPath: destination.path) { throw CocoaError(.fileWriteFileExists) }
            let staging = directory.appendingPathComponent("." + UUID().uuidString).appendingPathExtension(url.pathExtension)
            defer { try? manager.removeItem(at: staging) }
            try manager.copyItem(at: url, to: staging)
            guard try ComicFile.regular(staging) else { throw CocoaError(.fileReadNoPermission) }
            if url.pathExtension.lowercased() == "pdf" {
                guard let pdf = PDFDocument(url: staging), !pdf.isLocked, pdf.pageCount > 0 else {
                    throw CocoaError(.fileReadCorruptFile)
                }
            } else {
                let catalog = try ComicFile.index(staging, verify: true)
                _ = try ComicFile.image(staging, key: catalog.cover, pixels: 480)
            }
            try manager.moveItem(at: staging, to: destination)
        }.value
        let item = Self.local(destination)
        books.insert(item, at: 0)
        return item.id
    }

    func importBooks(_ urls: [URL]) async -> (added: [TitleID], error: String?) {
        var added = [TitleID](), failures = [String]()
        for url in urls {
            do { added.append(try await importBook(url)) }
            catch let error as CocoaError where error.code == .fileWriteFileExists {
                failures.append(url.lastPathComponent + " 已在书库中。更名后可另存一份。")
            } catch {
                failures.append(url.lastPathComponent + " 导入失败。请检查文件权限、剩余空间或文件是否加密、损坏。")
            }
        }
        return (added, failures.isEmpty ? nil : failures.joined(separator: "\n"))
    }
}

enum ComicFile {
    static let extensions = ["pdf", "zip", "cbz", "7z", "cb7"]
    static var types: [UTType] { extensions.compactMap { UTType(filenameExtension: $0) } }

    static func regular(_ url: URL) throws -> Bool {
        let info = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        return info.isRegularFile == true && info.isSymbolicLink != true
    }

    static func supports(_ url: URL) -> Bool {
        extensions.contains(url.pathExtension.lowercased()) && (try? regular(url)) == true
    }

    static func index(_ file: URL, verify: Bool = false, key: String = "", fallback: Int = 0) throws -> ComicIndex {
        let json = try comicIndex(path: file.path, verify: verify, savedKey: key, fallback: UInt32(clamping: fallback))
        let index = try JSONDecoder().decode(ComicIndex.self, from: Data(json.utf8))
        guard index.pages.indices.contains(index.resume) else { throw CocoaError(.fileReadCorruptFile) }
        return index
    }

    static func image(_ file: URL, key: String, pixels: Int) throws -> CGImage {
        let data = try comicPage(path: file.path, key: key)
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels
        ]
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return image
    }
}
