import Foundation
import ImageIO
import PDFKit
import UniformTypeIdentifiers
import SwiftUI
import ReVeneraCore

struct ShelfTitle: Identifiable, Hashable {
    let id: TitleID
    let name: String
    let file: URL?

    var isArchive: Bool { file.map { $0.pathExtension.lowercased() != "pdf" } ?? false }
    var origin: String { file == nil ? sourceName(id.source) : "本地漫画" }
}

struct PageMark: Codable, Hashable {
    let book: TitleID
    let page: Int
    let key, label: String

    var identity: String {
        let bookKey = readerIdentity(first: book.source, second: book.comic)
        return readerBookmarkKey(book: bookKey, key: key, page: Int32(clamping: page))
    }
}

private struct LibraryPreferences: Codable {
    var favorites = Set<TitleID>()
    var history = [TitleID]()
    var order: [TitleID: Int64]?
    var bookmarks: [PageMark]?
    var shortcuts = true
    var recent = true
    var layout: LocalLayout?
    var opens: [TitleID: Int]?
    var archiveTitles: [String: String]?
    var customTitles: [String: String]?
}

/// All windows share the library. C1 and navigation fixtures never read or write the user's files.
@MainActor
final class ReaderLibrary: ObservableObject {
    private let preferencesKey = "reader.library.v1"
    private let directory: URL?
    private let defaults: UserDefaults?
    private var preservedLayout: Any?
    var canEditLayout: Bool { preservedLayout == nil }
    @Published private var preferences = LibraryPreferences() {
        didSet {
            guard var data = try? JSONEncoder().encode(preferences) else { return }
            if let preservedLayout {
                // The layout shares a document with history and favorites. Keep
                // an unsupported version intact when those fields are updated.
                guard var object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
                object["layout"] = preservedLayout
                guard let merged = try? JSONSerialization.data(withJSONObject: object) else { return }
                data = merged
            }
            defaults?.set(data, forKey: preferencesKey)
        }
    }
    @Published private(set) var books: [ShelfTitle] = []
    @Published var disabledSources = Set<String>()
    let isDemo: Bool
    var onStar: ((ShelfTitle, Bool) -> Void)?
    var onRead: ((ShelfTitle) -> Void)?
    var privateReading: () -> Bool = { false }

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
        if let data = defaults.data(forKey: preferencesKey) {
            let decoder = JSONDecoder()
            if let stored = try? decoder.decode(LibraryPreferences.self, from: data), stored.layout?.valid != false {
                preferences = stored
            } else if var object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                      let unknown = object.removeValue(forKey: "layout") {
                preservedLayout = unknown
                if let rest = try? JSONSerialization.data(withJSONObject: object),
                   let stored = try? decoder.decode(LibraryPreferences.self, from: rest) {
                    preferences = stored
                }
            }
        }
        if let directory, let files = try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: nil, options: .skipsHiddenFiles
        ) {
            books = files.filter(ComicFile.supports)
                .map(local).sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        }
    }

    private func local(_ url: URL) -> ShelfTitle {
        // Enumeration can return a URL relative to its directory, whereas a
        // fresh import uses an absolute URL. Keep both titles tied to one path.
        let file = URL(fileURLWithPath: url.resolvingSymlinksInPath().path, isDirectory: false)
        let name = preferences.customTitles?[file.lastPathComponent] ?? preferences.archiveTitles?[file.lastPathComponent]
        return ShelfTitle(id: TitleID(source: "local", comic: file.lastPathComponent),
                          name: name ?? file.deletingPathExtension().lastPathComponent, file: file)
    }

    func hasCustomTitle(_ id: TitleID) -> Bool { preferences.customTitles?[id.comic] != nil }

    func rename(_ id: TitleID, to name: String?) {
        guard let index = books.firstIndex(where: { $0.id == id }), let file = books[index].file else { return }
        if let name {
            let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            if preferences.customTitles == nil { preferences.customTitles = [:] }
            preferences.customTitles?[id.comic] = trimmed
        } else {
            preferences.customTitles?.removeValue(forKey: id.comic)
        }
        books[index] = local(file)
    }

    var visible: [ShelfTitle] { books.filter { !disabledSources.contains($0.id.source) } }
    var ids: Set<TitleID> { Set(visible.map(\.id)) }
    var recent: [ShelfTitle] { preferences.history.compactMap(book) }
    var favorites: [ShelfTitle] { visible.filter { isFavorite($0.id) } }
    var layout: LocalLayout {
        preferences.layout ?? LocalLayout(shortcuts: preferences.shortcuts, recent: preferences.recent)
    }
    var showsShortcuts: Bool { layout.visible.contains { $0.kind == .shortcuts } }
    var showsRecent: Bool { layout.visible.contains { $0.kind == .recent } }

    func modules(_ value: LocalLayout) {
        if canEditLayout && value.valid { preferences.layout = value }
    }

    struct HomeTitles {
        var books = [ShelfTitle]()
        var hasNextBatch = false
    }

    // The Mac editor owns a separate layout, shared across all its windows.
    // Check the live instance before reading any collection or opening a card.
    func titles(in slot: LocalModule, current: LocalLayout, day: Int32, batch: Int32) -> HomeTitles {
        guard !slot.kind.online, current.permits("read", for: slot) else { return HomeTitles() }
        let items = visible
        let history = slot.collection == .history || slot.unreadOnly ? Set(preferences.history) : []
        let candidates = items.map {
            HomeBook(source: $0.id.source, id: $0.id.comic,
                     favorite: slot.collection == .favorites && isFavorite($0.id),
                     history: slot.collection == .history && history.contains($0.id),
                     read: slot.unreadOnly && history.contains($0.id),
                     opens: slot.kind == .ranking ? Int64(opens($0.id)) : 0)
        }
        let result = slot.selection(candidates, day: day, batch: batch)
        return HomeTitles(books: result.indices.map { items[Int($0)] },
                          hasNextBatch: slot.kind == .daily && Int(result.total) > slot.limit)
    }

    func moduleBook(_ id: TitleID, in slot: LocalModule, current: LocalLayout,
                    day: Int32, batch: Int32, editing: Bool = false) -> ShelfTitle? {
        guard current.permits("open-details", for: slot, editing: editing) else { return nil }
        return titles(in: slot, current: current, day: day, batch: batch).books.first { $0.id == id }
    }

    func hasRead(_ id: TitleID) -> Bool { preferences.history.contains(id) }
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
        guard let item = book(id) else { return }
        setFavorite(id, to: !isFavorite(id))
        if item.file != nil { onStar?(item, isFavorite(id)) }
    }

    func setFavorite(_ id: TitleID, to starred: Bool) {
        guard isFavorite(id) != starred else { return }
        if starred { preferences.favorites.insert(id) }
        else { preferences.favorites.remove(id) }
    }

    var bookmarks: [PageMark] {
        (preferences.bookmarks ?? []).filter { book($0.book) != nil }
    }

    func mark(_ item: ShelfTitle, page: Int, key: String = "", label: String = "") -> PageMark {
        PageMark(book: item.id, page: page, key: key, label: label.isEmpty ? "第 \(ReaderPage.number(page)) 页" : label)
    }

    func marked(_ point: PageMark) -> Bool {
        let id = point.identity
        return bookmarks.contains { $0.book == point.book && $0.identity == id }
    }

    func toggleMark(_ point: PageMark) {
        guard book(point.book)?.file != nil else { return }
        var marks = preferences.bookmarks ?? []
        let id = point.identity
        if marked(point) {
            marks.removeAll { $0.book == point.book && $0.identity == id }
        } else { marks.insert(point, at: 0) }
        preferences.bookmarks = marks
    }

    func historyRows(_ items: [ShelfTitle]) -> [ReaderEntry] {
        items.map { historyRow($0.id, in: preferences) }
    }

    private func historyRow(_ id: TitleID, in prefs: LibraryPreferences) -> ReaderEntry {
        ReaderEntry(book: readerIdentity(first: "@" + id.source, second: id.comic), chapter: "",
                    order: prefs.order?[id] ?? 0)
    }

    private func include(_ ids: [TitleID], in prefs: inout LibraryPreferences, time: Int64 = ReaderPage.stamp) {
        guard !ids.isEmpty else { return }
        if prefs.order == nil { prefs.order = [:] }
        for id in ids { prefs.order?[id] = time }
        let entries = ids + prefs.history
        let rows = entries.map { historyRow($0, in: prefs) }
        let plan = readerHistory(rows: rows, incoming: Int32(clamping: ids.count), privateMode: false, deleted: [])
        prefs.history = plan.recent.map { entries[Int($0)] }
    }

    func record(_ id: TitleID) {
        guard !privateReading(), let item = book(id) else { return }
        if item.file != nil { onRead?(item) }
        var updated = preferences
        include([id], in: &updated)
        if updated.opens == nil { updated.opens = [:] }
        updated.opens?[id, default: 0] += 1
        preferences = updated
    }

    // Both Apple readers store zero-based positions separately from list order.
    // Never persist a sample book, the original path, or a PDFKit "not found" value.
    func lastPage(_ book: ShelfTitle) -> Int {
        guard let file = book.file, let defaults else { return 0 }
        return ReaderPage.clamped(defaults.integer(forKey: "pdf.page." + file.lastPathComponent), count: Int(Int32.max))
    }

    func lastKey(_ book: ShelfTitle) -> String {
        guard let file = book.file else { return "" }
        return defaults?.string(forKey: "comic.key." + file.lastPathComponent) ?? ""
    }

    func progress(_ book: ShelfTitle) -> String {
        if let file = book.file, let label = defaults?.string(forKey: "comic.label." + file.lastPathComponent) {
            return label
        }
        return "第 \(ReaderPage.number(lastPage(book))) 页"
    }

    func rememberPage(_ index: Int, count: Int, in book: ShelfTitle, pageKey: String = "", label: String = "") {
        guard !privateReading(), let file = book.file, let defaults, count > 0, (0..<count).contains(index),
              self.book(book.id)?.file == file,
              lastPage(book) != index || lastKey(book) != pageKey || (!label.isEmpty && label != progress(book)) else { return }
        if !pageKey.isEmpty {
            defaults.set(pageKey, forKey: "comic.key." + file.lastPathComponent)
            defaults.set(label, forKey: "comic.label." + file.lastPathComponent)
        }
        defaults.set(index, forKey: "pdf.page." + file.lastPathComponent)
        if hasRead(book.id) {
            var updated = preferences
            include([book.id], in: &updated)
            preferences = updated
        } else { objectWillChange.send() }
    }

    func configure(shortcuts: Bool, recent: Bool) {
        modules(LocalLayout(shortcuts: shortcuts, recent: recent))
    }

    func clearProgress(_ ids: Set<TitleID>) {
        for id in ids where id.source == "local" {
            for prefix in ["pdf.page.", "comic.key.", "comic.label."] {
                defaults?.removeObject(forKey: prefix + id.comic)
            }
        }
        var updated = preferences
        let rows = preferences.history.map { historyRow($0, in: preferences) }
        let plan = readerHistory(rows: rows, incoming: 0, privateMode: false,
                                 deleted: ids.map { historyRow($0, in: preferences).book })
        updated.history = plan.recent.map { preferences.history[Int($0)] }
        for id in ids {
            updated.opens?.removeValue(forKey: id)
            updated.order?.removeValue(forKey: id)
        }
        preferences = updated
    }

    // All keys are derived from already-open local books. A backup never
    // supplies a path, a user-defaults key or a URL to open.
    var localPositions: [LocalPosition] {
        recent.filter { $0.file != nil }.map { book in
            LocalPosition(id: book.id.comic, title: book.name, page: ReaderPage.number(lastPage(book)),
                          pageKey: lastKey(book))
        }
    }

    var localPictures: [LocalPosition] {
        bookmarks.map { LocalPosition(id: $0.book.comic, title: book($0.book)?.name,
                                      page: ReaderPage.number($0.page), pageKey: $0.key) }
    }

    func mergePositions(_ positions: [LocalPosition], marks: [LocalPosition], order: Int64 = ReaderPage.stamp) throws -> () -> Void {
        guard let defaults else { throw CocoaError(.fileWriteNoPermission) }
        let before = preferences
        var keys = Set<String>()
        var old = [String: Any]()
        var changed = preferences
        var incoming = [TitleID]()
        var seen = Set<TitleID>()
        for entry in positions {
            let id = TitleID(source: "local", comic: entry.id)
            guard let title = book(id), let file = title.file, entry.page > 0,
                  seen.insert(id).inserted else { continue }
            for prefix in ["pdf.page.", "comic.key.", "comic.label."] {
                let key = prefix + file.lastPathComponent
                keys.insert(key)
                old[key] = defaults.object(forKey: key)
            }
            incoming.append(id)
            let heading = [entry.group, entry.chapter].compactMap { $0 }.filter { !$0.isEmpty }
            let caption = (heading + ["第 \(entry.page) 页"]).joined(separator: " · ")
            defaults.set(ReaderPage.index(entry.page), forKey: "pdf.page." + id.comic)
            if title.isArchive {
                defaults.set(entry.pageKey ?? "", forKey: "comic.key." + id.comic)
                defaults.set(caption, forKey: "comic.label." + id.comic)
            }
        }
        include(incoming, in: &changed, time: order)
        if !marks.isEmpty {
            var included = Set<String>()
            var result = [PageMark]()
            for point in marks {
                let id = TitleID(source: "local", comic: point.id)
                guard let title = book(id), title.file != nil, point.page > 0 else { continue }
                result.append(mark(title, page: ReaderPage.index(point.page), key: point.pageKey ?? ""))
            }
            changed.bookmarks = (result + (preferences.bookmarks ?? [])).filter { mark in
                included.insert(mark.identity).inserted
            }
        }
        preferences = changed
        return { [weak self] in
            for key in keys { defaults.set(old[key], forKey: key) }
            self?.preferences = before
        }
    }

    func removeCopy(_ title: ShelfTitle) throws {
        guard let directory = directory?.resolvingSymlinksInPath(), let file = title.file,
              book(title.id) == title, file.path == directory.appendingPathComponent(title.id.comic).path,
              file.deletingLastPathComponent().path == directory.path else {
            throw CocoaError(.fileWriteNoPermission)
        }
        do {
            guard try ComicFile.regular(file) else { throw CocoaError(.fileWriteNoPermission) }
            try FileManager.default.removeItem(at: file)
        } catch CocoaError.fileReadNoSuchFile, CocoaError.fileNoSuchFile {
            // A missing copy can still be removed from the shelf.
        }
        clearProgress([title.id])
        if isFavorite(title.id) { onStar?(title, false) }
        preferences.favorites.remove(title.id)
        preferences.bookmarks?.removeAll { $0.book == title.id }
        preferences.customTitles?.removeValue(forKey: title.id.comic)
        preferences.archiveTitles?.removeValue(forKey: title.id.comic)
        books.removeAll { $0.id == title.id }
    }

    func importPDF(_ url: URL) async throws -> TitleID {
        guard url.pathExtension.lowercased() == "pdf" else { throw CocoaError(.fileReadUnsupportedScheme) }
        return try await importBook(url)
    }

    func importBook(_ url: URL, folder: Bool = false) async throws -> TitleID {
        let suffix = folder ? "cbz" : url.pathExtension.lowercased()
        guard let directory, url.isFileURL, !url.lastPathComponent.hasPrefix("."),
              !url.lastPathComponent.isEmpty, ComicFile.extensions.contains(suffix) else {
            throw CocoaError(.fileReadUnsupportedScheme)
        }
        let filename = folder ? url.lastPathComponent + ".cbz" : url.lastPathComponent
        let destination = directory.appendingPathComponent(filename)
        let metadata = try await Task.detached(priority: .userInitiated) { () throws -> String? in
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            if !folder {
                guard try ComicFile.regular(url) else { throw CocoaError(.fileReadNoPermission) }
            }
            let manager = FileManager.default
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
            if manager.fileExists(atPath: destination.path) { throw CocoaError(.fileWriteFileExists) }
            let staging = directory.appendingPathComponent("." + UUID().uuidString).appendingPathExtension(suffix)
            defer { try? manager.removeItem(at: staging) }
            if folder {
                // Collect the selected tree in the sandbox while the panel's grant is live.
                try ComicFile.collect(url, to: staging)
            } else { try manager.copyItem(at: url, to: staging) }
            guard try ComicFile.regular(staging) else { throw CocoaError(.fileReadNoPermission) }
            var title: String?
            if suffix == "pdf" {
                guard let pdf = PDFDocument(url: staging), !pdf.isLocked, pdf.pageCount > 0 else {
                    throw CocoaError(.fileReadCorruptFile)
                }
            } else {
                // Folder conversion already validates all entries in the core.
                let catalog = try ComicFile.index(staging, verify: !folder)
                _ = try ComicFile.image(staging, key: catalog.cover, pixels: 480)
                if !catalog.title.isEmpty { title = catalog.title }
            }
            try manager.moveItem(at: staging, to: destination)
            return title
        }.value
        // Keep the title read during validation. A later launch only enumerates files.
        if metadata != nil && preferences.archiveTitles == nil { preferences.archiveTitles = [:] }
        preferences.archiveTitles?[destination.lastPathComponent] = metadata
        let item = local(destination)
        books.insert(item, at: 0)
        return item.id
    }

    func importBooks(_ urls: [URL], folder: Bool = false) async -> (added: [TitleID], error: String?) {
        var added = [TitleID](), failures = [String]()
        for url in urls {
            do { added.append(try await importBook(url, folder: folder)) }
            catch let error as CocoaError where error.code == .fileWriteFileExists {
                failures.append(url.lastPathComponent + " 已在书库中。更名后可另存一份。")
            } catch {
                failures.append(url.lastPathComponent + (folder
                    ? " 导入失败。请确认目录可读、包含支持的图片且有足够的存储空间。"
                    : " 导入失败。请检查文件权限、剩余空间或文件是否加密、损坏。"))
            }
        }
        return (added, failures.isEmpty ? nil : failures.joined(separator: "\n"))
    }
}

extension ComicFile {
    static var types: [UTType] { extensions.compactMap { UTType(filenameExtension: $0) } }

    static func image(_ file: URL, key: String, pixels: Int) throws -> CGImage {
        let data = try bytes(file, key: key)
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
