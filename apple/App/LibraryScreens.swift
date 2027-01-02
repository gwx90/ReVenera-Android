import SwiftUI
import PDFKit

struct LibraryScreens: View {
    let tab: ReaderTab
    @Binding var trail: ReaderTrail
    let wide: Bool
    @Binding var editing: Bool
    let edit: () -> Void
    let pick: () -> Void
    let resume: (ShelfTitle) -> Void
    @EnvironmentObject private var library: ReaderLibrary
    @ObservedObject private var saved = SavedStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @State private var onlineReading: SavedLaunch?
    @Environment(\.openWindow) private var openWindow
    @Environment(\.supportsMultipleWindows) private var multiple

    var body: some View {
        content
            .savedReader($onlineReading)
            .navigationTitle(LocalizedStringKey(tab == .home && !wide ? "ReVenera" : tab.title))
            .toolbar {
                if tab == .home {
                    ToolbarItem(placement: .primaryAction) {
                        NavigationLink(value: ReaderRoute.shelf(.settings)) {
                            Label("设置", systemImage: "gearshape")
                        }.accessibilityIdentifier("home.settings")
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button(action: edit) {
                            Label("自定义首页", systemImage: "slider.horizontal.3")
                        }
                        .keyboardShortcut("l", modifiers: [.command, .shift])
                        .accessibilityIdentifier("home.edit")
                    }
                    if multiple {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            Button { openWindow(id: "home") } label: {
                                Label("新建窗口", systemImage: "plus.rectangle.on.rectangle")
                            }
                            .keyboardShortcut("n")
                            .accessibilityIdentifier("reader.new-window")
                        }
                    }
                }
            }
    }

    @ViewBuilder private var content: some View {
        switch tab {
        case .home: home
        case .favorites:
            if !library.isDemo {
                SavedFavorites(local: library, showLocal: { trail.path.append(.work($0.id)) }, readLocal: resume)
            } else if library.favorites.isEmpty {
                EmptyShelf(icon: "star", title: "还没有收藏", text: "在作品详情中轻点星标，喜欢的漫画就会出现在这里。")
            } else {
                TitleList(books: library.favorites, trail: $trail)
            }
        case .explore:
            if library.visible.isEmpty {
                SourceDiscovery()
            } else {
                TitleList(books: library.visible, trail: $trail)
                    .toolbar {
                        if !library.isDemo {
                            ToolbarItem(placement: .primaryAction) { BrowseButton(destination: .discover) }
                        }
                    }
            }
        case .categories:
            List {
                if !library.isDemo { BrowseButton(destination: .categories) }
                Section("按来源浏览") {
                    let origins = Set(library.visible.map(\.origin)).union(["本地漫画"]).sorted()
                    ForEach(origins, id: \.self) { origin in
                        NavigationLink(value: ReaderRoute.category(origin)) {
                            Label(origin, systemImage: origin == "本地漫画" ? "books.vertical" : "globe")
                        }.accessibilityIdentifier("category." + origin)
                    }
                }
                ShelfButton(.sources)
            }
        case .search:
            TitleList(books: library.visible, trail: $trail)
                .searchable(text: $trail.query, prompt: "搜索漫画或来源")
                .toolbar {
                    if !library.isDemo {
                        ToolbarItem(placement: .primaryAction) {
                            BrowseButton(destination: .search, keyword: trail.query)
                        }
                    }
                }
        }
    }

    private var home: some View {
        let modules = library.layout.visible
        let latest = saved.history(in: library).first
        let compactImport = library.visible.isEmpty && (latest != nil || modules.contains { $0.kind.online })
        return ReadingPage { layout in
            VStack(alignment: .leading, spacing: Space.section) {
                if library.visible.isEmpty && !compactImport {
                    VStack(spacing: Space.item) {
                        WelcomeArt()
                            .frame(maxWidth: 320)
                            .aspectRatio(2, contentMode: .fit)
                            .accessibilityHidden(true)
                        Text("从一本漫画开始")
                            .font(ReadingFont.heading)
                            .accessibilityAddTraits(.isHeader)
                        Text("支持 PDF、CBZ、ZIP、7Z 和 CB7。导入后可离线阅读。")
                            .font(ReadingFont.body)
                            .foregroundStyle(.secondary)
                        Button(action: pick) {
                            Label("导入漫画", systemImage: "plus")
                                .font(ReadingFont.title)
                                .padding(.horizontal, Space.inset)
                        }
                        .buttonStyle(.borderedProminent)
                        .buttonBorderShape(.capsule)
                        .controlSize(.large)
                        .keyboardShortcut("o")
                        .accessibilityIdentifier("home.import")
                    }
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(.bottom, Space.related)
                }
                ForEach(modules) { slot in
                    switch slot.kind {
                    case .shortcuts:
                        VStack(alignment: .leading, spacing: Space.item) {
                            GroupTitle("快捷入口")
                            let columns = Array(repeating: GridItem(.flexible(), spacing: Space.item),
                                                count: layout.largeText ? 1 : (layout.canPair ? 4 : 2))
                            LazyVGrid(columns: columns, spacing: Space.item) {
                                ForEach([ShelfLink.local, .history, .updates, .pictures]) { link in
                                    NavigationLink(value: ReaderRoute.shelf(link)) {
                                        Label {
                                            Text(LocalizedStringKey(link.title)) + Text(" · \(saved.count(link, in: library))")
                                        } icon: { Image(systemName: link.icon) }
                                            .labelStyle(.titleAndIcon)
                                            .font(ReadingFont.title)
                                            .frame(maxWidth: .infinity, minHeight: Metric.target, alignment: .leading)
                                            .padding(.horizontal, Space.inset).padding(.vertical, Space.related)
                                            .readingSurface().contentShape(Rectangle())
                                    }.accessibilityIdentifier("quick." + link.rawValue)
                                }
                            }
                        }
                    case .recent:
                        if let last = latest?.local {
                            VStack(alignment: .leading, spacing: Space.item) {
                                GroupTitle(slot.kind.label)
                                TitleRow(book: last).readingSurface()
                                Button { resume(last) } label: {
                                    Label("接着读 · \(library.progress(last))", systemImage: "book.fill")
                                }
                                .accessibilityIdentifier("home.resume")
                            }
                        } else if let latest {
                            VStack(alignment: .leading, spacing: Space.item) {
                                GroupTitle(slot.kind.label)
                                OnlineHistoryCard(item: latest, reading: $onlineReading, prominent: true).readingSurface()
                            }
                        } else if let first = library.visible.first {
                            GroupTitle("我的漫画")
                            TitleRow(book: first).readingSurface()
                        }
                    case .sourceDaily, .sourceRanking:
                        HomeSourcePanel(slot: slot, edit: edit, current: { library.layout }, editing: { editing })
                    case .daily, .ranking:
                        LocalPanel(slot: slot, library: library, open: { trail.path.append(.work($0.id)) },
                                   edit: edit, current: { library.layout }, editing: { editing })
                    }
                }
                if modules.isEmpty {
                    Button("添加首页模块", action: edit).accessibilityIdentifier("home.addModules")
                }
                VStack(spacing: 0) {
                    if compactImport {
                        Button(action: pick) {
                            Label("导入漫画", systemImage: "plus")
                                .frame(maxWidth: .infinity, minHeight: Metric.target, alignment: .leading)
                                .padding(.horizontal, Space.inset).padding(.vertical, Space.related)
                                .contentShape(Rectangle())
                        }
                        .keyboardShortcut("o")
                        .accessibilityIdentifier("home.import")
                        Divider().padding(.leading, Space.inset)
                    }
                    if !library.showsShortcuts {
                        entry(.local)
                        Divider().padding(.leading, Space.inset)
                    }
                    entry(.sources)
                    if !library.isDemo {
                        Divider().padding(.leading, Space.inset)
                        entry(.downloads)
                    }
                }.readingSurface()
            }
            .frame(maxWidth: layout.canPair ? 744 : 560)
            .frame(maxWidth: .infinity)
        }
    }

    private func entry(_ link: ShelfLink) -> some View {
        NavigationLink(value: ReaderRoute.shelf(link)) {
            HStack(spacing: Space.item) {
                Image(systemName: link.icon).foregroundStyle(.tint)
                Text(LocalizedStringKey(link.title))
                Spacer()
                Image(systemName: "chevron.forward").font(ReadingFont.note).foregroundStyle(.secondary)
            }
            .frame(minHeight: Metric.target)
            .padding(.horizontal, Space.inset).padding(.vertical, Space.related)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("home." + link.rawValue)
    }
}

private struct GroupTitle: View {
    let title: String
    init(_ title: String) { self.title = title }
    var body: some View {
        Text(LocalizedStringKey(title)).font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
    }
}

private struct ShelfButton: View {
    let link: ShelfLink
    init(_ link: ShelfLink) { self.link = link }
    var body: some View {
        NavigationLink(value: ReaderRoute.shelf(link)) {
            Label(LocalizedStringKey(link.title), systemImage: link.icon)
        }.accessibilityIdentifier("link." + link.rawValue)
    }
}

private struct EmptyShelf<Actions: View>: View {
    let icon, title, text: String
    @ViewBuilder var actions: () -> Actions
    init(icon: String, title: String, text: String, @ViewBuilder actions: @escaping () -> Actions = { EmptyView() }) {
        self.icon = icon
        self.title = title
        self.text = text
        self.actions = actions
    }

    var body: some View {
        ReadingPage { _ in
            VStack(spacing: Space.inset) {
                Image(systemName: icon).font(.largeTitle).foregroundStyle(.secondary).accessibilityHidden(true)
                Text(LocalizedStringKey(title)).font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
                Text(text).foregroundStyle(.secondary)
                actions().buttonStyle(.bordered).controlSize(.large)
            }
            .frame(maxWidth: 440)
            .multilineTextAlignment(.center)
            .padding(.vertical, Space.page)
            .frame(maxWidth: .infinity)
        }
    }
}

struct ShelfScreen: View {
    let link: ShelfLink
    @Binding var trail: ReaderTrail
    let edit: () -> Void
    let pick: () -> Void
    let pickFolder: () -> Void
    let resume: (ShelfTitle) -> Void
    @State private var marked: PageMark?
    @State private var confirmingFolder = false
    @State private var cleaning = false
    @ObservedObject private var saved = SavedStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @EnvironmentObject private var library: ReaderLibrary

    var body: some View {
        content.navigationTitle(LocalizedStringKey(link.title)).navigationBarTitleDisplayMode(.inline)
            .fullScreenCover(isPresented: Binding(get: { marked != nil }, set: { if !$0 { marked = nil } })) {
                if let marked, let book = library.book(marked.book) { DocumentScreen(title: book, start: marked) }
            }
            .alert("将图片文件夹导入为一本漫画", isPresented: $confirmingFolder) {
                Button("选择文件夹", action: pickFolder)
                Button("取消", role: .cancel) {}
            } message: {
                Text("所选目录及子目录的图片将按章节保存为一本 CBZ。原文件夹和图片会保留。")
            }
    }

    @ViewBuilder private var content: some View {
        switch link {
        case .settings:
            List {
                Section("首页") {
                    Button(action: edit) { Label("模块", systemImage: "slider.horizontal.3") }
                        .accessibilityIdentifier("settings.edit")
                    ShelfButton(.sources)
                }
                Section("书库") {
                    ForEach([ShelfLink.local, .history, .updates, .pictures, .downloads]) { ShelfButton($0) }
                }
                if !library.isDemo {
                    Section("收藏") { FavoriteSettings() }
                    PreferenceLinks(library: library)
                }
            }
        case .sources:
            if library.books.contains(where: { $0.file == nil }) {
                List {
                    Section("测试来源") {
                        ForEach(Set(library.books.map(\.id.source)).sorted(), id: \.self) { source in
                            Toggle(sourceName(source), isOn: Binding(get: {
                                !library.disabledSources.contains(source)
                            }, set: { enabled in
                                if enabled { library.disabledSources.remove(source) }
                                else { library.disabledSources.insert(source) }
                            }))
                        }
                    }
                }
            } else {
                SourceManager { ShelfButton(.local) }
            }
        case .local:
            let local = library.visible.filter { $0.file != nil }
            let hasDownloads = !library.isDemo && saved.value?.downloads.isEmpty == false
            if local.isEmpty {
                EmptyShelf(icon: link.icon, title: "书库还是空的", text: "从「文件」选择 PDF、ZIP、CBZ、7Z 或 CB7，副本保存在本地书库。") {
                    if hasDownloads { ShelfButton(.downloads) }
                    Button("导入漫画", action: pick).accessibilityIdentifier("local.import")
                    Button("导入图片文件夹") { confirmingFolder = true }
                        .accessibilityIdentifier("local.folder")
                }
            } else {
                TitleList(books: local, trail: $trail)
                    .toolbar {
                        if hasDownloads { ShelfButton(.downloads) }
                        Button("导入漫画", action: pick)
                        Button { confirmingFolder = true } label: {
                            Label("导入图片文件夹", systemImage: "folder.badge.plus")
                        }.accessibilityIdentifier("local.folder")
                    }
            }
        case .history:
            let items = saved.history(in: library)
            if items.isEmpty {
                EmptyShelf(icon: link.icon, title: "暂无阅读历史", text: "打开漫画后，可以从这里再次找到它。") {
                    ShelfButton(.local)
                }
            } else {
                HistoryList(items: items, library: library) { book in
                    if book.file != nil { resume(book) }
                    else { trail.path.append(.work(book.id)) }
                }
                    .toolbar { Button("管理") { cleaning = true } }
                    .sheet(isPresented: $cleaning) { HistoryCleaner(library: library) }
            }
        case .updates:
            SavedUpdates()
        case .pictures:
            SavedPictures(local: library) { _, point in marked = point }
        case .downloads:
            SavedDownloads()
        }
    }
}

struct TitleList: View {
    let books: [ShelfTitle]
    @Binding var trail: ReaderTrail
    private var filtered: [ShelfTitle] {
        let term = trail.query.trimmingCharacters(in: .whitespacesAndNewlines)
        if term.isEmpty { return books }
        return books.filter { $0.name.localizedCaseInsensitiveContains(term) || $0.origin.localizedCaseInsensitiveContains(term) }
    }
    var body: some View {
        if filtered.isEmpty {
            EmptyShelf(icon: "magnifyingglass", title: trail.query.isEmpty ? "暂无漫画" : "没有找到漫画",
                       text: trail.query.isEmpty ? "导入漫画后，你可以在这里查找作品。" : "请尝试其他书名或来源。") {
                if trail.query.isEmpty { ShelfButton(.local) }
            }
        } else {
            ScrollView {
                if #available(iOS 17, *) {
                    rows.scrollTargetLayout()
                } else { rows }
            }
            .modifier(KeepPosition(anchor: $trail.firstVisible))
            .background(ReadingColors.page)
        }
    }

    private var rows: some View {
        LazyVStack(spacing: Space.item) {
            ForEach(filtered) { item in TitleRow(book: item).readingSurface() }
        }.frame(maxWidth: 744).padding(Space.inset)
    }
}

private struct KeepPosition: ViewModifier {
    @Binding var anchor: TitleID?
    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 17, *) { content.scrollPosition(id: $anchor, anchor: .top) }
        else { content }
    }
}

private struct TitleRow: View {
    let book: ShelfTitle
    @EnvironmentObject private var library: ReaderLibrary
    var body: some View {
        NavigationLink(value: ReaderRoute.work(book.id)) {
            HStack(spacing: Space.inset) {
                LocalCover(book: book).frame(width: Metric.thumbnail)
                VStack(alignment: .leading, spacing: Space.tight) {
                    Text(book.name).font(ReadingFont.title)
                    let index = library.lastPage(book)
                    Text(index > 0 || !library.lastKey(book).isEmpty ? book.origin + " · " + library.progress(book) : book.origin)
                        .foregroundStyle(.secondary).font(ReadingFont.metadata)
                }
                Spacer()
                Image(systemName: "chevron.forward").font(ReadingFont.note).foregroundStyle(.secondary)
            }
            .padding(Space.inset)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("work.\(book.id.source).\(book.id.comic)")
    }
}

struct WorkScreen: View {
    let book: ShelfTitle
    let read: () -> Void
    @EnvironmentObject private var library: ReaderLibrary
    var body: some View {
        ReadingPage { layout in
            VStack(spacing: Space.inset) {
                LocalCover(book: book).frame(width: min(layout.contentWidth, Metric.detailCover))
                Text(book.name).font(ReadingFont.book).accessibilityIdentifier("work.title")
                Text(book.origin).foregroundStyle(.secondary).accessibilityIdentifier("work.origin")
                let index = library.lastPage(book)
                let action = index > 0 || !library.lastKey(book).isEmpty ? "继续阅读 · " + library.progress(book) : "开始阅读"
                Button(book.file == nil ? "预览封面" : action, action: read)
                    .buttonStyle(.borderedProminent).controlSize(.large)
                    .accessibilityIdentifier("work.open")
                if book.file != nil { FavoriteMenu(book: book.savedBook); WorkReadingButton(book: book.savedBook) }
                BookManagement(book: book, library: library)
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
        }
        .navigationTitle("作品详情")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            let selected = library.isFavorite(book.id)
            Button { library.toggleFavorite(book.id) } label: {
                Label(LocalizedStringKey(selected ? "取消收藏" : "加入收藏"), systemImage: selected ? "star.fill" : "star")
            }.accessibilityIdentifier("work.favorite")
        }
    }
}

struct DocumentScreen: View {
    let title: ShelfTitle
    var start: PageMark?
    @EnvironmentObject private var library: ReaderLibrary
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            Group {
                if let url = title.file {
                    if title.isArchive {
                        ComicReader(book: title, file: url, library: library, start: start)
                    } else {
                        PDFReader(book: title, url: url, library: library, start: start?.page)
                    }
                } else {
                    LocalCover(book: title).padding(Space.section)
                }
            }
            .navigationTitle(title.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }.accessibilityIdentifier("reader.close")
                }
            }
        }
    }
}

private struct PDFReader: View {
    @StateObject private var state: PDFPosition
    @EnvironmentObject private var library: ReaderLibrary
    let book: ShelfTitle

    init(book: ShelfTitle, url: URL, library: ReaderLibrary, start: Int?) {
        self.book = book
        _state = StateObject(wrappedValue: PDFPosition(book: book, url: url, library: library, start: start))
    }

    var body: some View {
        if state.count > 0 {
            PDFPages(view: state.view)
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        PageStar(library: library, mark: library.mark(book, page: state.index))
                    }
                    ToolbarItemGroup(placement: .bottomBar) {
                        Button { if let previous = state.target(-1) { state.go(to: previous) } } label: {
                            Label("上一页", systemImage: "chevron.backward")
                        }
                        .keyboardShortcut(.leftArrow, modifiers: [])
                        .disabled(state.target(-1) == nil)
                        .accessibilityIdentifier("reader.previous")
                        Spacer()
                        Text("\(ReaderPage.number(state.index)) / \(state.count)")
                            .monospacedDigit()
                            .accessibilityLabel("第 \(ReaderPage.number(state.index)) 页，共 \(state.count) 页")
                            .accessibilityIdentifier("reader.page")
                        Spacer()
                        Button { if let next = state.target(1) { state.go(to: next) } } label: {
                            Label("下一页", systemImage: "chevron.forward")
                        }
                        .keyboardShortcut(.rightArrow, modifiers: [])
                        .disabled(state.target(1) == nil)
                        .accessibilityIdentifier("reader.next")
                    }
                }
        } else {
            Label("无法打开漫画，请检查 PDF 文件或重新导入。", systemImage: "exclamationmark.triangle")
                .padding(Space.section)
        }
    }
}

private struct PDFPages: UIViewRepresentable {
    let view: PDFView
    func makeUIView(context: Context) -> PDFView { view }
    func updateUIView(_ view: PDFView, context: Context) {}
}

private final class SizedPDFView: PDFView {
    var ready: (() -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        guard window != nil, bounds.width > 0, bounds.height > 0, let ready else { return }
        self.ready = nil
        DispatchQueue.main.async { ready() }
    }
}

@MainActor
private final class PDFPosition: NSObject, ObservableObject {
    let view = SizedPDFView()
    private let book: ShelfTitle
    private let library: ReaderLibrary
    private var restored = false
    @Published private(set) var index: Int
    var count: Int { view.document?.pageCount ?? 0 }

    init(book: ShelfTitle, url: URL, library: ReaderLibrary, start: Int?) {
        self.book = book
        self.library = library
        let document = PDFDocument(url: url)
        index = ReaderPage.clamped(start ?? library.lastPage(book), count: document?.pageCount ?? 0)
        super.init()
        guard let document, !document.isLocked, document.pageCount > 0 else { return }
        view.document = document
        view.autoScales = true
        // PDFKit initially announces page one. Wait for a laid-out view and seek before
        // allowing a page-change notification to overwrite the previous session.
        view.ready = { [weak self] in
            guard let self else { return }
            go(to: index)
            let scope = PreferenceScope.work(book.savedBook.identity.preferenceID)
            if PreferenceCenter.shared.model.options(scope).fitWidth == true, let page = view.currentPage {
                view.scaleFactor = view.bounds.width / max(1, page.bounds(for: .mediaBox).width)
            }
            restored = true
            library.record(book.id)
            changed()
        }
        NotificationCenter.default.addObserver(self, selector: #selector(changed),
                                               name: .PDFViewPageChanged, object: view)
    }

    func target(_ offset: Int) -> Int? { ReaderPage.step(from: index, count: count, by: offset) }

    func go(to target: Int) {
        guard (0..<count).contains(target), let page = view.document?.page(at: target) else { return }
        view.go(to: page)
        changed()
    }

    @objc private func changed() {
        guard restored, let document = view.document, let page = view.currentPage else { return }
        let number = document.index(for: page)
        guard (0..<document.pageCount).contains(number) else { return }
        if index != number { index = number }
        library.rememberPage(number, count: document.pageCount, in: book)
    }
}
