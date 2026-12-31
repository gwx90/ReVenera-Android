import Foundation
import PDFKit

/// Execute the same importer as the app in a private, disposable library on the Mac.
@main
struct ReaderLibraryCheck {
    @MainActor
    static func main() async throws {
        let manager = FileManager.default
        let folder = manager.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let shelf = folder.appendingPathComponent("Shelf")
        let suite = "ReVeneraTests-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        try manager.createDirectory(at: folder, withIntermediateDirectories: false)
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? manager.removeItem(at: folder)
        }
        let library = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(library.visible.isEmpty && library.recent.isEmpty && library.favorites.isEmpty)

        let url = folder.appendingPathComponent("测试书.pdf")
        let document = PDFDocument()
        document.insert(PDFPage(), at: 0)
        document.insert(PDFPage(), at: 1)
        precondition(document.write(to: url))
        let original = try Data(contentsOf: url)
        let id = try await library.importPDF(url)
        let stored = library.book(id)!.file!
        precondition(stored != url && PDFDocument(url: stored)?.pageCount == 2)
        precondition(manager.contentsEqual(atPath: stored.path, andPath: url.path))

        document.removePage(at: 1)
        precondition(document.write(to: url))
        do {
            _ = try await library.importPDF(url)
            fatalError("Duplicate import replaced a book")
        } catch let error as CocoaError where error.code == .fileWriteFileExists {}
        let after = try Data(contentsOf: stored)
        precondition(after == original)
        let corrupt = folder.appendingPathComponent("corrupt.pdf")
        try Data("broken".utf8).write(to: corrupt)
        do {
            _ = try await library.importPDF(corrupt)
            fatalError("Invalid PDF accepted")
        } catch let error as CocoaError where error.code == .fileReadCorruptFile {}
        let files = try manager.contentsOfDirectory(atPath: shelf.path)
        precondition(files == [url.lastPathComponent])

        library.record(id)
        library.record(id)
        let title = library.book(id)!
        library.rememberPage(1, count: 2, in: title)
        library.rememberPage(-1, count: 2, in: title)
        library.rememberPage(NSNotFound, count: 2, in: title)
        library.rememberPage(2, count: 2, in: title)
        library.toggleFavorite(id)
        library.configure(shortcuts: false, recent: true)
        let reopened = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(reopened.favorites.map(\.id) == [id] && reopened.recent.map(\.id) == [id])
        precondition(reopened.lastPage(title) == 1)
        precondition(!reopened.showsShortcuts && reopened.showsRecent)
        try manager.removeItem(at: stored)
        let missing = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(missing.favorites.isEmpty && missing.recent.isEmpty)
        print("ReaderLibrary: PDF copy, duplicates, corruption, history, favorites, PDF positions and preferences passed")
    }
}
