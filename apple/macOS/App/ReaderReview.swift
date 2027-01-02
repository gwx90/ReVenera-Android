#if DEBUG
import AppKit
import SwiftUI
import PDFKit
import UniformTypeIdentifiers

struct ReaderReviewWindow: NSViewRepresentable {
    let reader: MacReader
    let open: () -> Void
    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        Task { @MainActor in
            for _ in 0..<40 {
                if let window = view.window {
                    ReaderReview.attach(window, reader, open)
                    return
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
        return view
    }
    func updateNSView(_ view: NSView, context: Context) {}
}

@MainActor
enum ReaderReview {
    static let enabled = CommandLine.arguments.contains("-reviewReader")
    private static let live: (phase: String, profile: UUID)? = {
        let arguments = CommandLine.arguments
        guard let position = arguments.firstIndex(of: "-reviewReader"),
              let value = arguments.firstIndex(of: "-publicReader"),
              arguments.indices.contains(position + 1), arguments.indices.contains(value + 1),
              ["online", "offline", "reconnect"].contains(arguments[position + 1]),
              let profile = UUID(uuidString: arguments[value + 1]) else { return nil }
        return (arguments[position + 1], profile)
    }()
    private static let suite = "ReVeneraReview-" + (live?.profile ?? UUID()).uuidString
    static let defaults = UserDefaults(suiteName: suite)!
    static let directory = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
    private static var windows: [(NSWindow, MacReader)] = []
    static weak var panel: NSOpenPanel?
    private static var activity: NSObjectProtocol?

    static func start() {
        MacReview.emit("REVIEW_PID \(ProcessInfo.processInfo.processIdentifier)")
        MacReview.emit("STEP reader startup " + (live?.phase ?? "library"))
        activity = ProcessInfo.processInfo.beginActivity(options: .userInitiatedAllowingIdleSystemSleep,
                                                        reason: "Review ReVenera reader windows")
        DispatchQueue.main.asyncAfter(deadline: .now() + 15) {
            guard windows.isEmpty else { return }
            MacReview.emit("FAIL no reader window in this login session")
            exit(1)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + (live == nil ? 55 : 115)) {
            MacReview.emit("FAIL reader window review timed out")
            exit(1)
        }
    }

    static func attach(_ window: NSWindow, _ reader: MacReader, _ open: @escaping () -> Void) {
        guard !windows.contains(where: { $0.0 === window }) else { return }
        windows.append((window, reader))
        MacReview.emit("STEP reader window \(windows.count)")
        guard windows.count == 1 else { return }
        Task {
            var status: Int32 = 0
            do {
                if let live { try await checkPublic(window, reader, phase: live.phase) }
                else { try await check(window, reader, open) }
                MacReview.reportSuccess()
            } catch {
                let issue = error as NSError
                let message = (error as? Failure)?.step ?? (error as? SourceFailure)?.code ?? "\(issue.domain) \(issue.code)"
                MacReview.emit("FAIL reader " + message)
                status = 1
            }
            if live == nil || live?.phase == "reconnect" || status != 0 {
                defaults.removePersistentDomain(forName: suite)
                try? FileManager.default.removeItem(at: directory)
            } else {
                defaults.synchronize()
            }
            exit(status)
        }
    }

    private struct Failure: Error { let step: String }
    private static func require(_ ok: Bool, _ message: String) throws {
        if !ok { throw Failure(step: message) }
        MacReview.emit("STEP " + message)
    }

    private static func add(_ name: String, _ art: [String], library: ReaderLibrary) async throws -> ShelfTitle {
        let source = directory.appendingPathComponent("Originals")
        try FileManager.default.createDirectory(at: source, withIntermediateDirectories: true)
        let url = source.appendingPathComponent(name + ".pdf")
        let pdf = PDFDocument()
        for id in art {
            let renderer = ImageRenderer(content: CoverArt(sourceKey: "source_a", comicID: id)
                .frame(width: 480, height: 640))
            guard let image = renderer.nsImage, let page = PDFPage(image: image) else {
                throw Failure(step: "PDF fixture page")
            }
            pdf.insert(page, at: pdf.pageCount)
        }
        try require(pdf.write(to: url), "Wrote disposable PDF")
        let id = try await library.importPDF(url)
        guard let book = library.book(id) else { throw Failure(step: "missing PDF") }
        return book
    }

    // Read only the accessibility tree exposed by this process's own content view.
    private static func inspect(_ window: NSWindow, expecting element: String? = nil) async throws {
        // Virtual SwiftUI elements can be short-lived. Retain them throughout
        // a traversal so unrelated nodes cannot reuse the same object identity.
        var seen = [ObjectIdentifier: NSObject]()
        var identifiers = Set<String>(), labels = Set<String>()
        func value(_ node: NSObject, _ property: String) -> AnyObject? {
            let sel = NSSelectorFromString(property)
            guard node.responds(to: sel) else { return nil }
            return node.perform(sel)?.takeUnretainedValue()
        }
        func visit(_ node: NSObject) {
            guard seen.count < 750, seen[ObjectIdentifier(node)] == nil else { return }
            seen[ObjectIdentifier(node)] = node
            if let id = value(node, "accessibilityIdentifier") as? String { identifiers.insert(id) }
            for key in ["accessibilityLabel", "accessibilityTitle"] {
                if let label = value(node, key) as? String { labels.insert(label) }
            }
            for key in ["accessibilityChildren", "accessibilityChildrenInNavigationOrder",
                        "accessibilityVisibleChildren", "accessibilityContents", "accessibilityRows"] {
                if let children = value(node, key) as? [Any] {
                    for case let child as NSObject in children { visit(child) }
                }
            }
            if let scroll = node as? NSScrollView, let document = scroll.documentView { visit(document) }
            if let view = node as? NSView { view.subviews.forEach(visit) }
        }

        // SwiftUI may publish the new view's accessibility children after the
        // first rendered frame. Each attempt inspects one complete tree.
        let attempts = live != nil && element == "picture.save" ? 72 : 12
        for attempt in 0..<attempts {
            if attempt > 0 { try await MacReview.settle() }
            seen.removeAll()
            identifiers.removeAll()
            labels.removeAll()
            if let content = window.contentView { visit(content) }
            visit(window)
            if let element {
                if identifiers.contains(element) {
                    MacReview.emit("STEP AX found " + element)
                    return
                }
                if attempt == attempts - 1 {
                    MacReview.emit("STEP AX expected " + element + ", found " + identifiers.sorted().joined(separator: ", "))
                }
                continue
            }
            let count = identifiers.filter { $0.hasPrefix("shortcut.") }.count
            let resume = labels.contains { $0.contains("继续阅读") && $0.contains("远行") && $0.contains("第 2 页") }
            MacReview.emit("STEP AX nodes \(seen.count), shortcuts \(count), named resume \(resume)")
            if count == 4 && resume && identifiers.contains("reader.resume") {
                let actions = seen.values.compactMap { $0 as? NSButton }.filter {
                    $0.accessibilityIdentifier() == "reader.resume"
                }
                guard let action = actions.first, action.isEnabled, !action.isHiddenOrHasHiddenAncestor else {
                    throw Failure(step: "Resume button must be visible and enabled")
                }
                action.performClick(nil)
                return
            }
            if attempt == 0 || attempt == 11 {
                let sidebar = identifiers.filter { $0.hasPrefix("sidebar.") }.count
                let named = identifiers.contains("reader.resume")
                MacReview.emit("STEP AX sidebar \(sidebar), labels \(labels.count), resume identifier \(named)")
                MacReview.emit("STEP AX identifiers \(identifiers.sorted())")
            }
        }
        throw Failure(step: element ?? "Accessible shortcuts and second-page resume label")
    }

    private static func cancel(_ type: UTType, in target: MacReader, other: MacReader) async throws {
        for _ in 0..<10 where panel == nil || !target.editor.choosingFile { try await MacReview.settle() }
        let correct = panel?.allowedContentTypes.contains(type) == true
        MacReview.emit("STEP File panel \(panel != nil), type \(correct), active \(target.editor.choosingFile), other \(other.editor.busy)")
        guard let current = panel, correct, target.editor.choosingFile, !other.editor.busy else {
            panel?.cancel(nil)
            throw Failure(step: "File command routing")
        }
        current.cancel(nil)
        for _ in 0..<10 where target.editor.choosingFile { try await MacReview.settle() }
        try require(!target.editor.busy && !other.editor.busy, "Cancel \(type.identifier) in focused window")
        panel = nil
    }

    private static func checkBrowse(_ window: NSWindow, _ reader: MacReader) async throws {
        reader.select(.explore)
        try await inspect(window, expecting: "browse.book.f5_a.007")
        try await MacReview.capture("OnlineDiscover", window)
        let store = SourceStore.shared
        let query = SourceRequest(op: "feed", key: "f5_a", kind: "search", keyword: "风")
        let page: BrowsePage = try await store.browse(query, revision: store.revision("f5_a"))
        guard let book = page.comics.first, book.id == "007", book.title == "风眼", book.details else {
            throw Failure(step: "Discover and search must agree on the first book")
        }
        // Present the same detail component with the real source identity.
        // A separate hosting controller doesn't inherit the review window's
        // accessibility environment when no assistive technology is active.
        let content = SourceSheet(title: "作品详情") {
            BrowseDetailPage(identity: book.identity)
        }
        .environment(\.accessibilityEnabled, true)
        let host = NSHostingController(rootView: content)
        let sheet = NSWindow(contentViewController: host)
        sheet.setContentSize(NSSize(width: 620, height: 690))
        window.beginSheet(sheet, completionHandler: nil)
        defer {
            window.endSheet(sheet)
            reader.select(.home)
        }
        do {
            try await inspect(sheet, expecting: "browse.read")
        } catch {
            try? await MacReview.capture("OnlineDetail", sheet)
            throw error
        }
        try await MacReview.capture("OnlineDetail", sheet)
    }

    private static func checkHomeSources(_ window: NSWindow, _ reader: MacReader) async throws {
        let store = SourceStore.shared
        guard let source = store.state?.item("f5_a"), let digest = source.scriptDigest else {
            throw Failure(step: "Missing source identity")
        }
        let original = reader.editor.store.current.modules
        @MainActor func show(_ layout: LocalLayout) throws {
            var draft = reader.editor.store.current
            draft.configure(layout)
            try reader.editor.store.save(draft)
        }
        var daily = LocalModule(.sourceDaily)
        daily.style = .list
        daily.chooseSource(source.key, period: nil)
        daily.approveScript(digest)
        try show(LocalLayout([daily]))
        try await inspect(window, expecting: "module.book." + daily.id + ".007")
        try await MacReview.capture("HomeSource", window)

        // The two offline fixtures both use 007. The accessible cards must
        // remain distinct and display their actual source names.
        daily.includeSource("b2_other", enabled: true)
        daily.tagInput = "风"
        guard let selection = HomeSourceSelection(slot: daily, state: store.state) else {
            throw Failure(step: "Missing second source identity")
        }
        selection.approve(&daily)
        try show(LocalLayout([daily]))
        for key in ["f5_a", "b2_other"] {
            try await inspect(window, expecting: "module.book." + daily.id + "." + key + ".007")
        }
        try await MacReview.capture("HomeSourceMixed", window)
        let rendered = daily
        daily.approveScript(nil)
        try show(LocalLayout([daily]))
        try await inspect(window, expecting: "module.configure." + daily.id)
        try require(!reader.editor.store.current.modules.permits("open-details", for: rendered),
                    "Revocation disabled the previous Home card")
        try show(original)
    }

    private static func checkSaved(_ window: NSWindow, _ reader: MacReader) async throws {
        let source = SourceStore.shared
        let store = SavedStore.shared
        let detail: BrowseDetail = try await source.browse(
            SourceRequest(op: "detail", key: "f5_a", id: "007"), revision: source.revision("f5_a"))
        guard let chapter = detail.chapters.last, chapter.group == "下卷" else {
            throw Failure(step: "Download requires the second volume")
        }
        try await store.apply(SourceRequest(op: "folder", folder: "航海"))
        try await store.apply(SourceRequest(op: "favorite", book: detail.book, chapters: detail.chapters, folder: "航海"))
        try await store.apply(SourceRequest(op: "enqueue", book: detail.book, chapters: [chapter]))
        reader.select(.favorites)
        try await inspect(window, expecting: "saved.book.f5_a.007")
        for _ in 0..<16 where store.value?.offline(detail.book, chapter: chapter) == nil {
            try await MacReview.settle()
        }
        let offline = store.value?.offline(detail.book, chapter: chapter)
        try require(offline?.done == 2, "Download the selected chapter, not the full series")
        let _: SourceState = try await source.perform(SourceRequest(op: "enable", key: "f5_a", value: false))
        try await store.apply(SourceRequest(op: "clearCache"))
        reader.select(.downloads)
        try await inspect(window, expecting: "download.read.f5_a.007.e/2")
        try await MacReview.capture("SavedDownloads", window)
        let pages: BrowsePages = try await source.browse(
            SourceRequest(op: "offlinePages", key: "f5_a", id: "007", chapter: .id(chapter.id),
                          group: chapter.group), revision: 0)
        guard let last = pages.images.last else { throw Failure(step: "Get offline image") }
        let result = try await store.apply(SourceRequest(op: "picture", url: last, page: 1,
                                                       chapter: .info(chapter), book: detail.book))
        try require(result.pictures.first?.page == 1, "Save a page with its source disabled")
        reader.select(.pictures)
        try await inspect(window, expecting: "picture.read.f5_a.007")
        reader.select(.home)
    }

    // Each launch goes through the actual window, settings, source registry,
    // downloader and renderer. Only a generated UUID can select a review profile.
    private static func checkPublic(_ window: NSWindow, _ reader: MacReader, phase: String) async throws {
        window.setContentSize(NSSize(width: 1080, height: 816))
        NSApp.activate()
        window.makeKeyAndOrderFront(nil)
        let source = SourceStore.shared
        let saved = SavedStore.shared
        let preferences = PreferenceCenter.shared
        let offline = phase == "offline"
        let key = "xkcd"
        let id = "614"
        for _ in 0..<18 where saved.value == nil { try await MacReview.settle() }
        try require(saved.value != nil && source.state?.external == false, "Opened restricted profile")
        let policy: NetworkPolicy = try await source.perform(SourceRequest(op: "networkOptions"))
        try require(policy.offline == offline && preferences.model.offline == offline, "Verified launch network policy")
        if phase == "online" {
            try require(source.state?.items.isEmpty == true, "No script samples or preinstalled sources")
            let preview: SourcePreview = try await source.perform(SourceRequest(op: "prepare", builtin: key))
            let _: SourceState = try await source.perform(SourceRequest(op: "commit", ticket: preview.ticket))
            let result: BrowsePage = try await source.browse(SourceRequest(op: "feed", key: key, kind: "search",
                keyword: id, options: [], page: 1), revision: source.revision(key))
            try require(result.comics.first?.id == id, "Search found xkcd issue 614")
        }
        let request = SourceRequest(op: offline ? "offlineDetail" : "detail", key: key, id: id)
        let detail: BrowseDetail = try await source.browse(request, revision: source.revision(key))
        guard let chapter = detail.chapters.first, detail.chapters.count == 1, detail.book.title == "Woodpecker" else {
            throw Failure(step: "Resolve issue 614")
        }
        let book = detail.book
        let position = BrowseHistory.shared.value.last(in: detail, fullCatalog: !offline)
        if phase != "online" {
            try require(position?.index == 0 && position?.page == 0, "Found persisted chapter and page")
            try require(saved.value?.offline(book, chapter: chapter) != nil, "Local chapter available")
            reader.select(.favorites)
            try await inspect(window, expecting: "saved.book.xkcd.614")
            reader.select(.local)
            try await inspect(window, expecting: "download.read.xkcd.614." + chapter.id)
        }
        let start = BrowseStart(chapter: position?.index ?? 0, page: position?.page ?? 0)
        let view = BrowseReader(detail: detail, start: start, offline: offline)
            .environment(\.accessibilityEnabled, true)
            .environment(\.locale, Locale(identifier: "zh-Hans"))
        let sheet = NSWindow(contentViewController: NSHostingController(rootView: view))
        sheet.setContentSize(NSSize(width: 780, height: 640))
        window.beginSheet(sheet, completionHandler: nil)
        defer { window.endSheet(sheet) }
        // In macOS the scroll canvas may not expose the image as a separate
        // AX node. This button appears only after the page has been decoded.
        try await inspect(sheet, expecting: "picture.save")
        try await MacReview.capture("Public-" + phase, sheet)
        try require(BrowseHistory.shared.value.last(in: detail)?.page == 0, "Displayed issue and saved reading position")
        if phase == "online" {
            try await saved.apply(SourceRequest(op: "favorite", book: book, chapters: detail.chapters,
                                                folder: saved.defaultFolder))
            try await saved.apply(SourceRequest(op: "enqueue", book: book, chapters: [chapter]))
            for _ in 0..<48 where saved.value?.offline(book, chapter: chapter) == nil {
                try await MacReview.settle()
            }
            try require(saved.value?.offline(book, chapter: chapter)?.done == 1, "Downloaded issue 614")
            try await saved.apply(SourceRequest(op: "clearCache"))
        }
        if phase != "reconnect" {
            let changed: NetworkPolicy = try await source.perform(SourceRequest(op: "networkOptions", offline: !offline))
            preferences.model.offline = changed.offline
        }
    }

    private static func check(_ window: NSWindow, _ reader: MacReader, _ open: () -> Void) async throws {
        window.setContentSize(NSSize(width: 1080, height: 816))
        NSApp.activate()
        window.makeKeyAndOrderFront(nil)
        let library = reader.library
        try require(library.visible.isEmpty, "No samples on first launch")
        try await MacReview.capture("LibraryEmpty", window)
        try await checkBrowse(window, reader)
        try await MacReview.settle()
        try await checkHomeSources(window, reader)
        try await checkSaved(window, reader)
        try await MacReview.settle()
        let a = try await add("远行", ["42", "90"], library: library)
        let b = try await add("风眼", ["57", "31"], library: library)
        reader.read(a)
        reader.go(to: 1)
        try await MacReview.capture("LibraryPage", window)
        try require(reader.page == 1 && reader.document?.pageCount == 2, "Read page two")
        let foreground = MacReview.checkForeground(window)
        if foreground {
            try await MacReview.shortcut("[", code: 33, in: window)
            try require(reader.document == nil && reader.current == a, "Back to details")
        } else {
            // End the PDF session before testing restoration independently.
            reader.select(.home)
            try await MacReview.settle()
        }
        // Commit a conflicting library change after preview. Neither the PDF
        // position nor the unrelated folder may be lost on failed apply.
        let transfer = LibraryTransfer.shared
        let backup = try await transfer.export(library, excluding: [])
        library.clearProgress([a.id])
        let stale = try await transfer.prepare(backup, for: library, excluding: [])
        try await SavedStore.shared.apply(SourceRequest(op: "folder", folder: "预览后新增"))
        do {
            try await transfer.apply(stale, to: library)
            throw Failure(step: "Stale backup applied")
        } catch let error as SourceFailure where error.code == "conflict" {}
        try require(library.lastPage(a) == 0 && library.recent.isEmpty, "Reject stale backup and roll back PDF history")
        let fresh = try await transfer.prepare(backup, for: library, excluding: [])
        try await transfer.apply(fresh, to: library)
        try require(library.lastPage(a) == 1 && library.recent.first == a, "Restore second PDF page and history")
        library.toggleFavorite(a.id)
        reader.select(.home)
        try await MacReview.capture("LibraryHome", window)
        try await inspect(window)
        try await MacReview.settle()
        try require(reader.current == a && reader.page == 1 && reader.document != nil, "Activate accessible resume button")
        reader.select(.home)
        reader.search("风")
        try await MacReview.capture("LibraryFind", window)
        reader.select(.favorites)
        reader.reviewDark = true
        try await MacReview.capture("LibraryStars", window)
        if foreground {
            try await MacReview.shortcut("\r", code: 36, in: window)
            try require(reader.current == a && reader.page == 1 && reader.document != nil, "Resume exact page")
        }
        open()
        for _ in 0..<20 where windows.count < 2 { try await MacReview.settle() }
        try require(windows.count == 2, "Second window")
        let (second, other) = windows[1]
        second.makeKeyAndOrderFront(nil)
        second.setContentSize(NSSize(width: 656, height: 600))
        other.columns = .detailOnly
        other.show(b)
        try await MacReview.capture("LibraryNarrow", second)
        if foreground {
            try await MacReview.shortcut("o", code: 31, in: second)
            try await cancel(.pdf, in: other, other: reader)
            try require(!other.editor.busy && other.current == b, "Cancel preserves selection")
            try await MacReview.settle()
            second.makeKeyAndOrderFront(nil)
            other.importFolder()
            try await cancel(.folder, in: other, other: reader)
            try require(other.current == b, "Cancel folder preserves selection")
            try await MacReview.settle()
            window.makeKeyAndOrderFront(nil)
            try await MacReview.settle()
            try await MacReview.shortcut("i", code: 34, in: window)
            try await cancel(.json, in: reader, other: other)
            try await MacReview.settle()
            try await MacReview.shortcut("[", code: 33, in: window)
            try require(reader.document == nil && reader.current == a && other.current == b, "Independent shortcut")
        }
        reader.editor.edit()
        other.editor.edit()
        reader.editor.draft?.setHidden(true, for: "local.recent")
        reader.editor.save()
        try require(other.editor.isStale, "Reject stale personal editor")
        other.editor.reload()
        other.editor.draft?.setHidden(true, for: "local.shortcuts")
        other.editor.save()
        try require(reader.editor.store.current.visibleIDs.isEmpty, "All modules hidden")
        reader.select(.local)
        try await MacReview.settle()
        let restarted = ReaderLibrary(directory: directory, defaults: defaults)
        let reopened = MacReader(restarted, layout: reader.editor.layout, defaults: defaults)
        try require(restarted.favorites.first == a && restarted.recent.first == a &&
                    reopened.lastPage(a) == 1 && restarted.visible.count == 2, "Reopen library with page and star")
    }
}
#endif
