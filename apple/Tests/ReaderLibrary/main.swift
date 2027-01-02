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
        // This is the original PDF-only settings format.
        defaults.set(Data(#"{"favorites":[],"history":[],"shortcuts":false,"recent":true}"#.utf8),
                     forKey: "reader.library.v1")
        let library = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(!library.showsShortcuts && library.showsRecent)
        precondition(library.visible.isEmpty && library.recent.isEmpty && library.favorites.isEmpty)
        // Opening or editing other library data cannot erase a newer module format.
        let old = defaults.data(forKey: "reader.library.v1")
        let newer = #"{"favorites":[],"history":[],"shortcuts":true,"recent":false,"layout":{"schemaVersion":7,"future":true}}"#
        defaults.set(Data(newer.utf8), forKey: "reader.library.v1")
        let protected = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(!protected.canEditLayout && protected.showsShortcuts && !protected.showsRecent)
        protected.modules(LocalLayout())
        protected.clearProgress([])
        let retained = try JSONSerialization.jsonObject(with: defaults.data(forKey: "reader.library.v1")!) as! [String: Any]
        precondition((retained["layout"] as? [String: Any])?["future"] as? Bool == true)
        defaults.set(old, forKey: "reader.library.v1")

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
        let privateSnapshot = defaults.data(forKey: "reader.library.v1")
        reopened.privateReading = { true }
        reopened.record(id)
        reopened.rememberPage(0, count: 2, in: title)
        precondition(defaults.data(forKey: "reader.library.v1") == privateSnapshot)
        precondition(reopened.lastPage(title) == 1)
        try manager.removeItem(at: stored)
        let missing = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(missing.favorites.isEmpty && missing.recent.isEmpty)
        let sample = URL(fileURLWithPath: "../protocol/reading/chapters.cbz")
        let archive = folder.appendingPathComponent("测试书.cbz")
        let damaged = folder.appendingPathComponent("损坏.cbz")
        try manager.copyItem(at: sample, to: archive)
        try Data("invalid".utf8).write(to: damaged)
        let partial = await missing.importBooks([damaged, archive, archive])
        precondition(partial.added.count == 1 && partial.error?.contains("损坏.cbz") == true)
        let comic = missing.book(partial.added[0])!
        let privateFile = comic.file!
        precondition(privateFile != archive && manager.contentsEqual(atPath: archive.path, andPath: privateFile.path))
        // Simulate losing access to the picked file. Reading must use only the private copy.
        let elsewhere = folder.appendingPathComponent("external.cbz")
        try manager.moveItem(at: archive, to: elsewhere)
        let index = try ComicFile.index(privateFile)
        let key = index.pages[2].key
        let label = index.position(at: 2, chapters: index.chapters)
        let actual = try ComicFile.image(privateFile, key: key, pixels: 192)
        precondition(actual.width == 144 && actual.height == 192)
        missing.record(comic.id)
        missing.toggleFavorite(comic.id)
        missing.rememberPage(2, count: 4, in: comic, pageKey: key, label: label)
        var home = LocalLayout()
        home.add(.ranking)
        home.add(.ranking)
        home.slots[3].collection = .history
        home.slots[3].authorize(true)
        missing.modules(home)
        let launched = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(launched.lastKey(comic) == key && launched.progress(comic) == label)
        precondition(launched.lastPage(comic) == 2 && launched.opens(comic.id) == 1)
        precondition(launched.layout == home)
        precondition(launched.titles(in: home.slots[2], current: launched.layout, day: 20_000, batch: 0).books.isEmpty)
        let ranked = launched.titles(in: home.slots[3], current: launched.layout, day: 20_000, batch: 0).books
        precondition(launched.recent.map(\.id) == [comic.id], "Reopened history must contain the imported CBZ ID")
        precondition(ranked.map(\.id) == [comic.id], "The authorized ranking should resolve the same ID")
        precondition(ranked[0].file?.path == privateFile.path)
        precondition(manager.contentsEqual(atPath: ranked[0].file!.path, andPath: elsewhere.path))
        precondition(ranked == [comic], "Reconstructed shelf title must match the imported title")
        var updated = home
        updated.slots[2].authorize(true)
        launched.modules(updated)
        let a = updated.slots[2], b = updated.slots[3]
        func card(_ slot: LocalModule) -> ShelfTitle? {
            launched.moduleBook(comic.id, in: slot, current: launched.layout, day: 20_000, batch: 0)
        }
        precondition(card(a) == comic && card(b) == comic)
        updated.slots[2].authorize(false)
        launched.modules(updated)
        precondition(card(a) == nil && card(b) == comic)
        updated.slots[3].collection = .favorites
        launched.modules(updated)
        precondition(card(b) == nil)
        updated.slots[3].authorize(true)
        launched.modules(updated)
        precondition(card(updated.slots[3]) == comic)
        launched.toggleFavorite(comic.id)
        precondition(card(updated.slots[3]) == nil)
        launched.toggleFavorite(comic.id)
        let point = launched.mark(comic, page: 2, key: key, label: label)
        launched.toggleMark(point)
        precondition(launched.marked(launched.mark(comic, page: 3, key: key)))
        precondition(!launched.marked(launched.mark(comic, page: 2, key: "other")))
        launched.rename(comic.id, to: " 修订版 ")
        let edited = ReaderLibrary(directory: shelf, defaults: defaults)
        let rename = edited.book(comic.id)!
        precondition(rename.name == "修订版" && rename.file == comic.file)
        precondition(edited.lastKey(rename) == key && edited.favorites == [rename] && edited.recent == [rename])
        precondition(edited.marked(point) && edited.bookmarks.first?.key == key)
        let before = try ComicFile.bytes(privateFile, key: index.cover)
        let afterRename = try ComicFile.index(rename.file!, key: edited.lastKey(rename))
        let renamedCover = try ComicFile.bytes(rename.file!, key: afterRename.cover)
        precondition(renamedCover == before && afterRename.resume == 2)
        // An already-open reader can still save the next stable key after another window renames the book.
        let next = afterRename.pages[3]
        edited.rememberPage(3, count: 4, in: comic, pageKey: next.key,
                            label: afterRename.position(at: 3, chapters: afterRename.chapters))
        precondition(edited.lastKey(rename) == next.key && edited.lastPage(rename) == 3)
        edited.rename(comic.id, to: nil)
        precondition(edited.book(comic.id) == comic)
        edited.clearProgress([comic.id])
        precondition(edited.recent.isEmpty && edited.favorites == [comic])
        precondition(edited.lastKey(comic).isEmpty && edited.lastPage(comic) == 0)
        precondition(manager.fileExists(atPath: privateFile.path))
        let restore = LocalPosition(id: comic.id.comic, page: 3, pageKey: key, group: "卷二", chapter: "第10话")
        let malicious = LocalPosition(id: "../old.cbz", page: 1)
        let undo = try edited.mergePositions([restore, malicious], marks: [restore])
        let migrated = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(migrated.recent == [comic] && migrated.lastPage(comic) == 2 && migrated.lastKey(comic) == key)
        let originalChapter = try ComicFile.index(privateFile, key: migrated.lastKey(comic), fallback: migrated.lastPage(comic))
        precondition(originalChapter.resume == 2 && originalChapter.pages[2].group == "卷二")
        precondition(defaults.object(forKey: "pdf.page.../old.cbz") == nil)
        undo()
        let rollback = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(rollback.lastPage(comic) == 0 && rollback.recent.isEmpty && rollback.bookmarks == [point])
        // The shared exchange file identifies chapters.cbz. It was imported
        // under a new name. Reopen that exact page in the real private copy.
        struct Archive: Decodable { let host: BackupHost }
        let fixture = URL(fileURLWithPath: "../protocol/library/v1/reading.json")
        let shared = try JSONDecoder().decode(Archive.self, from: Data(contentsOf: fixture))
        let known = BookFiles(edited.books)
        precondition(known.containsCopies([comic.id.comic]))
        precondition(!known.containsCopies([comic.id.comic, "missing.pdf"]))
        precondition(!known.containsCopies([elsewhere.path]))
        let review = try known.forImport(shared.host)
        precondition(review.mapping["chapters.cbz"] == comic.id.comic && review.local.count == 1)
        precondition(known.unchanged(review.fingerprints))
        let restorePrevious = try edited.mergePositions(review.local, marks: review.pictures)
        let imported = ReaderLibrary(directory: shelf, defaults: defaults)
        let end = try ComicFile.index(privateFile, key: imported.lastKey(comic), fallback: imported.lastPage(comic))
        precondition(imported.lastPage(comic) == 3 && end.resume == 3)
        precondition(end.pages[end.resume].key == "卷二/第10话/10.png")
        let rendered = try ComicFile.image(privateFile, key: end.pages[end.resume].key, pixels: 192)
        precondition(rendered.width == actual.width && rendered.height == actual.height)
        let exported = try known.forExport(BackupHost(local: imported.localPositions))
        precondition(exported.local?.first?.digest == shared.host.local?.first?.digest)
        precondition(exported.local?.first?.page == 4 && exported.local?.first?.chapter == "第10话")
        var wrong = exported
        wrong.local?[0].digest = String(repeating: "0", count: 64)
        let mismatch = try known.forImport(wrong)
        precondition(mismatch.local.isEmpty && mismatch.missing)
        var removed = exported
        removed.local?[0].pageKey = "missing.png"
        do {
            _ = try known.forImport(removed)
            fatalError("An unavailable path must not fall back to its old ordinal")
        } catch is CocoaError {}
        do {
            _ = try known.forImport(wrong, favorites: [comic.id.comic])
            fatalError("A same-named different file must never be starred")
        } catch PortableFileProblem.conflictingFavorite {}
        restorePrevious()
        try edited.removeCopy(comic)
        precondition(!known.containsCopies([comic.id.comic]))
        precondition(!known.unchanged(review.fingerprints))
        precondition(edited.visible.isEmpty && edited.favorites.isEmpty && edited.bookmarks.isEmpty)
        precondition(manager.fileExists(atPath: elsewhere.path) && !manager.fileExists(atPath: privateFile.path))
        let titled = try await edited.importBook(URL(fileURLWithPath: "build/inserted.cbz"))
        precondition(edited.book(titled)?.name == "新篇章")
        edited.rename(titled, to: "另存")
        let retitled = ReaderLibrary(directory: shelf, defaults: defaults)
        precondition(retitled.book(titled)?.name == "另存")
        retitled.rename(titled, to: nil)
        precondition(retitled.book(titled)?.name == "新篇章" && titled.comic == "inserted.cbz")
        let photos = folder.appendingPathComponent("照片书")
        let chapter = photos.appendingPathComponent("卷一/第3话")
        try manager.createDirectory(at: chapter, withIntermediateDirectories: true)
        let page = chapter.appendingPathComponent("1.png")
        try ComicFile.bytes(sample, key: key).write(to: page)
        let album = try await retitled.importBook(photos, folder: true)
        let albumBook = retitled.book(album)!
        precondition(album.comic == "照片书.cbz" && albumBook.name == "照片书")
        let albumIndex = try ComicFile.index(albumBook.file!)
        precondition(albumIndex.pages.first?.key == "卷一/第3话/1.png")
        do {
            _ = try await retitled.importBook(photos, folder: true)
            fatalError("Repeated folder import replaced the existing copy")
        } catch let error as CocoaError where error.code == .fileWriteFileExists {}
        try retitled.removeCopy(albumBook)
        precondition(manager.fileExists(atPath: page.path))
        let info = photos.appendingPathComponent("metadata.json")
        try Data(#"{"title":"目录标题"}"#.utf8).write(to: info)
        let labeledAlbum = try await retitled.importBook(photos, folder: true)
        precondition(labeledAlbum == album && retitled.book(labeledAlbum)?.name == "目录标题")
        try retitled.removeCopy(retitled.book(labeledAlbum)!)
        precondition(manager.fileExists(atPath: info.path) && manager.fileExists(atPath: page.path))
        print("ReaderLibrary: single folder, nested chapter, duplicate, metadata and retained originals passed")
        print("ReaderLibrary: metadata titles, local rename, reset and original file identity passed")
        print("ReaderLibrary: mixed import, lost source, native decode, grants, history and scoped removal passed")
        print("ReaderLibrary: PDF copy, duplicates, corruption, history, favorites, PDF positions and preferences passed")
    }
}
