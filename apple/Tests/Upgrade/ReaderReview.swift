#if DEBUG
// Linked only into disposable copies of both debug applications. The normal
// app, including its library, preferences, source manager and renderer, is used.
extension ReaderReview {
    private static func checkUpgrade(_ window: NSWindow, _ reader: MacReader) async throws {
        NSApp.activate()
        window.setContentSize(NSSize(width: 1080, height: 816))
        window.makeKeyAndOrderFront(nil)
        let library = reader.library
        let phase = CommandLine.arguments.last
        let revision = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String
        try require(revision == (phase == "Current" ? "4" : "3"), "Loaded the correct app build")
        if phase == "Previous" {
            try require(library.visible.isEmpty, "Install into a clean library")
            let incoming = directory.appendingPathComponent("incoming")
            try FileManager.default.createDirectory(at: incoming, withIntermediateDirectories: true)
            let path = incoming.appendingPathComponent("chapters.cbz")
            try Data(base64Encoded: "CBZ_BYTES")!.write(to: path)
            let imported = try await library.importBook(path)
            library.toggleFavorite(imported)
            try FileManager.default.removeItem(at: incoming)
        }
        guard let book = library.visible.first, let file = book.file else { throw Failure(step: "Installed comic") }
        try require(library.isFavorite(book.id), "Favorite present")
        let index = try ComicFile.index(file)
        func record(_ page: Int) {
            library.record(book.id)
            library.rememberPage(page, count: index.pages.count, in: book, pageKey: index.pages[page].key,
                                 label: index.position(at: page, chapters: index.chapters))
        }
        if phase == "Previous" { record(2) }
        let page = phase == "Rollback" ? 3 : 2
        try require(library.lastPage(book) == page && library.lastKey(book) == index.pages[page].key,
                    "Restored grouped chapter and page")
        try require(index.pages[page].group == "卷二" && index.pages[page].chapter == "第10话", "Correct volume")
        reader.read(book)
        // The reader exposes its page chooser on macOS. The capture also
        // checks that the actual page has the expected green or violet pixels.
        try await inspect(window, expecting: "comic.position")
        try await MacReview.capture("Upgrade-" + (phase ?? ""), window)
        if phase == "Current" {
            reader.select(.home)
            try await MacReview.settle()
            record(3)
            reader.read(book)
            try await inspect(window, expecting: "comic.position")
            try await MacReview.capture("Upgrade-Advanced", window)
        }
        defaults.synchronize()
    }
}
#endif
