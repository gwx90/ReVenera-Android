import AppKit
import PDFKit
import SwiftUI

struct ReaderShelf: View {
    @ObservedObject var library: ReaderLibrary
    @ObservedObject private var saved = SavedStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @State private var reader: MacReader
    @SceneStorage("revenera.mac.reader.v1") private var snapshot: Data?
    @State private var restored = false
    @State private var cleaning = false
    @Environment(\.openWindow) private var openWindow
    @Environment(\.readingReducedMotion) private var reducedMotion
    @Environment(\.opaqueControls) private var opaque
    @Environment(\.accessibilityEnabled) private var accessibilityActive

    init(library: ReaderLibrary, layout: PersonalLayout, defaults: UserDefaults) {
        self.library = library
        _reader = State(initialValue: MacReader(library, layout: layout, defaults: defaults))
    }

    var body: some View {
        @Bindable var reader = reader
        NavigationSplitView(columnVisibility: $reader.columns) {
            List(selection: Binding<MacSection?>(get: { reader.location.section }, set: {
                if let section = $0 { reader.select(section) }
            })) {
                Section("浏览") { entries([.home, .favorites, .explore, .categories]) }
                Section("书库") { entries([.local, .history, .updates, .pictures, .downloads]) }
                Section("来源") { entries([.sources]) }
            }
            .listStyle(.sidebar)
            .navigationSplitViewColumnWidth(min: 168, ideal: 208, max: 320)
        } detail: {
            content
                // The split view hosts its detail in a separate AppKit view.
                .environment(\.accessibilityEnabled, accessibilityActive)
                .navigationTitle(reader.current == nil && reader.location.origin == nil ? Text(LocalizedStringKey(reader.heading)) : Text(reader.heading))
                .frame(minWidth: 360, maxWidth: .infinity, maxHeight: .infinity)
                .toolbar { toolbar }
                .searchable(text: Binding(get: { reader.location.query }, set: reader.search),
                            isPresented: $reader.find, placement: .toolbar, prompt: "搜索漫画或来源")
        }
        .frame(minWidth: 600, minHeight: 420)
        .focusedSceneValue(\.reader, reader)
        .onExitCommand { if !reader.editor.busy { reader.back() } }
        .onAppear {
            guard !restored else { return }
            restored = true
            if snapshot == nil {
                let page = PreferenceCenter.shared.model.start
                reader.select(page == "library" ? .local : page == "follow" ? .updates : MacSection(rawValue: page) ?? .home)
            }
            guard reader.defaults === UserDefaults.standard, let snapshot,
                  var saved = try? JSONDecoder().decode(MacLocation.self, from: snapshot) else { return }
            if let id = saved.title, library.book(id) == nil { saved.title = nil }
            if let source = saved.origin, !library.visible.contains(where: { $0.origin == source }) {
                saved.origin = nil
            }
            reader.location = saved
        }
        .onChange(of: library.ids) { _, ids in
            if let id = reader.location.title, !ids.contains(id) { reader.select(reader.location.section) }
        }
        .savedReader($reader.onlineReading)
        .sheet(isPresented: $cleaning) { HistoryCleaner(library: library) }
        .onChange(of: reader.location) { _, value in
            if restored, !library.privateReading(), reader.defaults === UserDefaults.standard { snapshot = try? JSONEncoder().encode(value) }
        }
        .sheet(isPresented: Binding(get: { reader.editor.draft != nil }, set: { if !$0 { reader.editor.draft = nil } })) {
            LayoutEditor(shelf: reader.editor, names: PersonalLayout.names)
        }
        .alert("无法完成操作", isPresented: Binding(get: { reader.editor.problem != nil }, set: {
            if !$0 { reader.editor.problem = nil }
        })) { Button("好", role: .cancel) {} } message: { Text(reader.editor.problem ?? "") }
        .transaction { if reducedMotion { $0.disablesAnimations = true } }
        #if DEBUG
        .preferredColorScheme(ReaderReview.enabled ? (reader.reviewDark ? .dark : .light) : nil)
        .background {
            if ReaderReview.enabled {
                ReaderReviewWindow(reader: reader) { openWindow(id: "shelf") }
            }
        }
        #endif
    }

    private func entries(_ sections: [MacSection]) -> some View {
        ForEach(sections, id: \.self) { section in
            Label(LocalizedStringKey(section.label.0), systemImage: section.label.1)
                .tag(section)
                .accessibilityIdentifier("sidebar." + section.rawValue)
        }
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        if reader.canGoBack {
            ToolbarItem(placement: .navigation) {
                Button("返回", systemImage: "chevron.backward", action: reader.back)
                    .help("返回（⌘[）").accessibilityIdentifier("reader.back")
            }
        }
        if let pdf = reader.document {
            ToolbarItemGroup {
                if let current = reader.current {
                    PageStar(library: library, mark: library.mark(current, page: reader.page))
                }
                Button("上一页", systemImage: "chevron.left") {
                    if let previous = reader.target(-1) { reader.go(to: previous) }
                }.disabled(reader.target(-1) == nil).keyboardShortcut(.leftArrow, modifiers: [])
                Text("\(ReaderPage.number(reader.page)) / \(pdf.pageCount)").monospacedDigit()
                    .accessibilityLabel("第 \(ReaderPage.number(reader.page)) 页，共 \(pdf.pageCount) 页")
                Button("下一页", systemImage: "chevron.right") {
                    if let next = reader.target(1) { reader.go(to: next) }
                }.disabled(reader.target(1) == nil).keyboardShortcut(.rightArrow, modifiers: [])
            }
        } else if reader.archive == nil {
            if reader.location.section == .explore, reader.current == nil, !library.isDemo, !library.visible.isEmpty {
                ToolbarItem { BrowseButton(destination: .discover) }
            }
            if reader.current == nil && !library.isDemo {
                if reader.location.section == .categories {
                    ToolbarItem { BrowseButton(destination: .categories) }
                }
                ToolbarItem { BrowseButton(destination: .search, keyword: reader.location.query) }
            }
            if reader.location.section == .history, reader.current == nil, reader.latest != nil {
                ToolbarItem { Button("管理阅读历史", systemImage: "checklist") { cleaning = true } }
            }
            ToolbarItem {
                Button("打开漫画", systemImage: "plus", action: reader.importBook)
                    .help("打开漫画并保存副本（⌘O）").disabled(reader.editor.busy)
                    .accessibilityIdentifier("reader.open")
            }
            if reader.location.section == .local && reader.current == nil {
                if !library.visible.isEmpty, saved.value?.downloads.isEmpty == false {
                    ToolbarItem {
                        Button("下载管理", systemImage: "arrow.down.circle") { reader.select(.downloads) }
                    }
                }
                ToolbarItem {
                    Button("导入图片文件夹", systemImage: "folder.badge.plus", action: reader.importFolder)
                        .help("将文件夹导入为一本漫画（⇧⌘O）").disabled(reader.editor.busy)
                }
            }
            if reader.location == MacLocation() {
                #if compiler(>=6.2)
                if #available(macOS 26.0, *), !opaque {
                    ToolbarItem { editButton.buttonStyle(.glass) }.sharedBackgroundVisibility(.hidden)
                } else {
                    ToolbarItem { editButton }
                }
                #else
                ToolbarItem { editButton }
                #endif
            }
        }
    }

    private var editButton: some View {
        Button("自定义首页", systemImage: "slider.horizontal.3", action: reader.editor.edit)
            .help("编辑首页布局（⇧⌘L）").disabled(!reader.editor.canEdit)
            .accessibilityIdentifier("reader.edit")
    }

    @ViewBuilder private var content: some View {
        if let pdf = reader.document {
            MacPages(document: pdf, reader: reader).id(ObjectIdentifier(pdf))
        } else if let book = reader.archive, let file = book.file {
            ComicReader(book: book, file: file, library: library, start: reader.marked).id(book.id)
        } else if let book = reader.current {
            ReadingPage { _ in
                VStack(spacing: Space.inset) {
                    thumbnail(book, width: Metric.detailCover)
                    Text(book.name).font(ReadingFont.book).textSelection(.enabled)
                    Text(book.origin).foregroundStyle(.secondary)
                    HStack(spacing: Space.item) {
                        if book.file != nil {
                            Button(reader.lastPage(book) > 0 || !library.lastKey(book).isEmpty ? "继续阅读 · " + library.progress(book) : "开始阅读",
                                   systemImage: "book") { reader.read(book) }.buttonStyle(.borderedProminent)
                        }
                        star(book)
                    }
                    .controlSize(.large)
                    if book.file != nil { FavoriteMenu(book: book.savedBook); WorkReadingButton(book: book.savedBook) }
                    BookManagement(book: book, library: library)
                }
                .frame(maxWidth: .infinity)
            }
        } else if !reader.location.query.isEmpty {
            let matches = library.visible.filter {
                $0.name.localizedStandardContains(reader.location.query) ||
                $0.origin.localizedStandardContains(reader.location.query)
            }
            if matches.isEmpty { ContentUnavailableView.search(text: reader.location.query) }
            else { books(matches) }
        } else {
            section
        }
    }

    @ViewBuilder private var section: some View {
        switch reader.location.section {
        case .home: home
        case .favorites:
            if !library.isDemo {
                NavigationStack {
                    SavedFavorites(local: library, showLocal: reader.show, readLocal: { reader.read($0) })
                }
            } else if library.favorites.isEmpty { empty("还没有收藏", "star", "在作品详情中点击星标，或右键点按漫画加入收藏。") }
            else { books(library.favorites) }
        case .history:
            let items = saved.history(in: library)
            if items.isEmpty { empty("还没有阅读记录", "clock", "开始阅读后，可以从这里继续。") }
            else {
                HistoryList(items: items, library: library) { book in
                    if book.file != nil { reader.read(book) }
                    else { reader.show(book) }
                }
            }
        case .explore:
            if library.visible.isEmpty { NavigationStack { SourceDiscovery() } }
            else { books(library.visible) }
        case .local:
            if !library.visible.isEmpty { books(library.visible) }
            else if !library.isDemo && saved.value?.downloads.isEmpty == false { SavedDownloads() }
            else { welcome }
        case .categories:
            if let origin = reader.location.origin {
                books(library.visible.filter { $0.origin == origin })
            } else if library.visible.isEmpty { welcome }
            else {
                List {
                    Section("按来源浏览") {
                        ForEach(Set(library.visible.map(\.origin)).sorted(), id: \.self) { origin in
                            Button { reader.location.origin = origin } label: {
                                Label(origin, systemImage: "books.vertical")
                            }
                        }
                    }
                }
            }
        case .updates: NavigationStack { SavedUpdates() }
        case .pictures: SavedPictures(local: library) { book, point in reader.read(book, start: point) }
        case .downloads: SavedDownloads()
        case .sources:
            SourceManager {
                Button("浏览本地漫画") { reader.select(.local) }
            }
        }
    }

    private func empty(_ name: String, _ icon: String, _ description: String) -> some View {
        ContentUnavailableView {
            Label(name, systemImage: icon)
        } description: { Text(description) } actions: {
            Button("浏览本地漫画") { reader.select(.local) }
        }
    }

    private var welcome: some View {
        VStack(spacing: Space.item) {
            WelcomeArt().frame(width: 288, height: 144).accessibilityHidden(true)
            Text("从一本漫画开始").font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
            Text("支持 PDF、CBZ、ZIP、7Z 和 CB7。导入后可离线阅读。").foregroundStyle(.secondary)
            Button("打开漫画…", systemImage: "plus", action: reader.importBook)
                .buttonStyle(.borderedProminent).controlSize(.large).disabled(reader.editor.busy)
        }
        .frame(maxWidth: .infinity).padding(.vertical, Space.section)
    }

    private var home: some View {
        let modules = reader.editor.store.current.modules.visible
        let latest = reader.latest
        return ReadingPage { layout in
            VStack(alignment: .leading, spacing: Space.section) {
                if let warning = reader.editor.layoutWarning { Label(warning, systemImage: "exclamationmark.triangle") }
                if library.visible.isEmpty && latest == nil && !modules.contains(where: { $0.kind.online }) { welcome }
                ForEach(modules) { slot in
                    if slot.kind == .shortcuts {
                        heading("快捷入口")
                        shortcuts(columns: layout.contentWidth < 600 ? 2 : 4)
                    } else if slot.kind.online {
                        HomeSourcePanel(slot: slot, edit: reader.editor.edit,
                                        current: { reader.editor.store.current.modules }, editing: { reader.editor.draft != nil })
                    } else if slot.kind == .daily || slot.kind == .ranking {
                        LocalPanel(slot: slot, library: library, open: reader.show, edit: reader.editor.edit,
                                   current: { reader.editor.store.current.modules }, editing: { reader.editor.draft != nil })
                    } else if let recent = latest?.local {
                        heading("继续阅读")
                        HStack(spacing: Space.section) {
                            thumbnail(recent, width: Metric.wideReadingCover)
                            VStack(alignment: .leading, spacing: Space.related) {
                                Text(recent.name).font(.title.bold())
                                Text(library.progress(recent)).foregroundStyle(.secondary)
                                Label("继续阅读", systemImage: "book.fill").foregroundStyle(.tint)
                            }
                            Spacer()
                            Image(systemName: "chevron.forward").foregroundStyle(.secondary)
                        }
                        .padding(Space.inset).readingSurface().contentShape(Rectangle())
                        .accessibilityHidden(true)
                        .overlay {
                            ShelfAction(id: "reader.resume", label: "继续阅读，\(recent.name)，\(library.progress(recent))") {
                                reader.read(recent)
                            }
                        }
                    } else if let latest {
                        heading("继续阅读")
                        OnlineHistoryCard(item: latest, reading: Binding(
                            get: { reader.onlineReading }, set: { reader.onlineReading = $0 }), prominent: true)
                            .readingSurface()
                    }
                }
                if modules.isEmpty {
                    Text("已隐藏所有首页模块。").foregroundStyle(.secondary)
                    HStack(spacing: Space.item) {
                        Button("本地漫画", systemImage: "books.vertical") { reader.select(.local) }
                            .accessibilityIdentifier("home.local")
                        SettingsLink { Label("设置", systemImage: "gearshape") }
                        Button("编辑模块", action: reader.editor.edit).disabled(!reader.editor.canEdit)
                    }
                }
                if !library.visible.isEmpty {
                    heading("本地书架")
                    grid(Array(library.visible.prefix(8)))
                }
            }
            .accessibilityElement(children: .contain)
        }
    }

    private func shortcuts(columns: Int) -> some View {
        let entries: [MacSection] = [.local, .history, .updates, .pictures]
        return Grid(horizontalSpacing: Space.item, verticalSpacing: Space.item) {
            ForEach(0..<(entries.count / columns), id: \.self) { row in
                GridRow {
                    ForEach(0..<columns, id: \.self) { column in
                        shortcut(entries[row * columns + column])
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
    }

    private func shortcut(_ entry: MacSection) -> some View {
        let count = ShelfLink(rawValue: entry.rawValue).map { saved.count($0, in: library) } ?? 0
        return VStack(spacing: Space.related) {
            Image(systemName: entry.label.1).font(.title2).foregroundStyle(.tint)
            Text(entry.label.0).font(ReadingFont.title)
            Text("\(count)").foregroundStyle(.secondary)
        }
        .padding(.vertical, Space.inset).frame(maxWidth: .infinity).readingSurface()
        .accessibilityHidden(true)
        .overlay {
            ShelfAction(id: "shortcut." + entry.rawValue, label: entry.label.0, value: String(count)) {
                reader.select(entry)
            }
        }
    }

    private func heading(_ title: String) -> some View {
        Text(title).font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
    }

    private func books(_ titles: [ShelfTitle]) -> some View {
        ReadingPage { _ in grid(titles) }
    }

    private func grid(_ titles: [ShelfTitle]) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 136, maximum: 196), spacing: Space.inset)],
                  alignment: .leading, spacing: Space.section) {
            ForEach(titles) { book in
                Button { reader.show(book) } label: {
                    VStack(alignment: .leading, spacing: Space.related) {
                        thumbnail(book, width: nil)
                        HStack {
                            Text(book.name).font(ReadingFont.title).lineLimit(1)
                            if library.isFavorite(book.id) {
                                Image(systemName: "star.fill").foregroundStyle(.tint).accessibilityLabel("已收藏")
                            }
                        }
                        Text(book.origin).foregroundStyle(.secondary)
                    }
                    .contentShape(Rectangle())
                }.buttonStyle(.plain)
                .accessibilityIdentifier("title." + book.id.comic)
                .contextMenu {
                    if book.file != nil { Button("阅读") { reader.read(book) } }
                    star(book)
                }
            }
        }
    }

    private func star(_ book: ShelfTitle) -> some View {
        let saved = library.isFavorite(book.id)
        return Button(saved ? "取消收藏" : "加入收藏", systemImage: saved ? "star.fill" : "star") {
            library.toggleFavorite(book.id)
        }
    }

    private func thumbnail(_ book: ShelfTitle, width: CGFloat?) -> some View {
        LocalCover(book: book).frame(width: width)
    }
}

/// A native, focusable button owns activation and the accessible name. SwiftUI
/// draws the card underneath, without exposing a second set of labels to VoiceOver.
private struct ShelfAction: NSViewRepresentable {
    let id: String
    let label: String
    var value: String?
    let activate: () -> Void

    @MainActor final class Coordinator: NSObject {
        var activate: (() -> Void)?
        @objc func pressed() { activate?() }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeNSView(context: Context) -> NSButton {
        let button = NSButton(title: "", target: context.coordinator, action: #selector(Coordinator.pressed))
        button.isBordered = false
        button.focusRingType = .exterior
        button.setButtonType(.momentaryLight)
        button.setAccessibilityElement(true)
        return button
    }

    func updateNSView(_ button: NSButton, context: Context) {
        context.coordinator.activate = activate
        button.setAccessibilityIdentifier(id)
        button.setAccessibilityLabel(label)
        button.setAccessibilityValue(value)
        button.toolTip = label
    }

    func sizeThatFits(_ proposal: ProposedViewSize, nsView: NSButton, context: Context) -> CGSize? {
        proposal.replacingUnspecifiedDimensions()
    }
}

private struct MacPages: NSViewRepresentable {
    let document: PDFDocument
    let reader: MacReader
    @ObservedObject private var settings = PreferenceCenter.shared
    private var fitWidth: Bool {
        guard let book = reader.current else { return false }
        return settings.model.options(.work(book.savedBook.identity.preferenceID)).fitWidth == true
    }

    func makeNSView(context: Context) -> PDFView {
        let view = PDFView()
        view.displayMode = .singlePage
        view.document = document
        view.autoScales = true
        view.setAccessibilityLabel("漫画页面")
        NotificationCenter.default.addObserver(context.coordinator, selector: #selector(Coordinator.changed(_:)),
                                               name: .PDFViewPageChanged, object: view)
        return view
    }

    func updateNSView(_ view: PDFView, context: Context) {
        guard let page = document.page(at: reader.page) else { return }
        if view.currentPage !== page { view.go(to: page) }
        if fitWidth, view.bounds.width > 0 {
            view.scaleFactor = view.bounds.width / max(1, page.bounds(for: .mediaBox).width)
        } else if !fitWidth { view.autoScales = true }
    }

    func makeCoordinator() -> Coordinator { Coordinator(reader) }
    @MainActor final class Coordinator: NSObject {
        let reader: MacReader
        init(_ reader: MacReader) { self.reader = reader }
        @objc func changed(_ notification: Notification) {
            guard let view = notification.object as? PDFView, let doc = view.document,
                  doc === reader.document, let page = view.currentPage else { return }
            let index = doc.index(for: page)
            if index != reader.page { reader.go(to: index) }
        }
    }
}
