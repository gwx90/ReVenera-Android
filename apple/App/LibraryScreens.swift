import SwiftUI
import PDFKit

struct LibraryScreens: View {
    let tab: ReaderTab
    @Binding var trail: ReaderTrail
    let wide: Bool
    let edit: () -> Void
    let pick: () -> Void
    @EnvironmentObject private var library: ReaderLibrary
    @Environment(\.openWindow) private var openWindow
    @Environment(\.supportsMultipleWindows) private var multiple

    var body: some View {
        content
            .navigationTitle(tab == .home && !wide ? "ReVenera" : tab.title)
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
            if library.favorites.isEmpty {
                EmptyShelf(icon: "star", title: "还没有收藏", text: "在作品详情中轻点星标，喜欢的漫画就会出现在这里。")
            } else {
                TitleList(books: library.favorites, trail: $trail)
            }
        case .explore:
            if library.visible.isEmpty {
                EmptyShelf(icon: "safari", title: "发现漫画", text: "添加漫画源后，在这里浏览推荐和排行。") {
                    ShelfButton(.sources)
                }
            } else {
                TitleList(books: library.visible, trail: $trail)
            }
        case .categories:
            List {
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
        }
    }

    private var home: some View {
        ReadingPage { layout in
            VStack(alignment: .leading, spacing: Space.section) {
                if library.visible.isEmpty {
                    VStack(spacing: Space.item) {
                        WelcomeArt()
                            .frame(maxWidth: 320)
                            .aspectRatio(2, contentMode: .fit)
                            .accessibilityHidden(true)
                        Text("从一本漫画开始")
                            .font(ReadingFont.heading)
                            .accessibilityAddTraits(.isHeader)
                        Text("导入本地 PDF，随时离线阅读。")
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
                } else if library.showsRecent, let last = library.recent.first {
                    GroupTitle("最近阅读")
                    TitleRow(book: last).readingSurface()
                } else {
                    GroupTitle("我的漫画")
                    TitleRow(book: library.visible[0]).readingSurface()
                }
                if library.showsShortcuts {
                    VStack(alignment: .leading, spacing: Space.item) {
                        GroupTitle("快捷入口")
                        let columns = Array(repeating: GridItem(.flexible(), spacing: Space.item),
                                            count: layout.largeText ? 1 : (layout.canPair ? 4 : 2))
                        LazyVGrid(columns: columns, spacing: Space.item) {
                            ForEach([ShelfLink.local, .history, .updates, .pictures]) { link in
                                NavigationLink(value: ReaderRoute.shelf(link)) {
                                    Label(link.title, systemImage: link.icon)
                                        .labelStyle(.titleAndIcon)
                                        .font(ReadingFont.title)
                                        .frame(maxWidth: .infinity, minHeight: Metric.target, alignment: .leading)
                                        .padding(.horizontal, Space.inset).padding(.vertical, Space.related)
                                        .readingSurface().contentShape(Rectangle())
                                }.accessibilityIdentifier("quick." + link.rawValue)
                            }
                        }
                    }
                }
                VStack(spacing: 0) {
                    if !library.showsShortcuts {
                        entry(.local)
                        Divider().padding(.leading, Space.inset)
                    }
                    entry(.sources)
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
                Text(link.title)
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
        Text(title).font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
    }
}

private struct ShelfButton: View {
    let link: ShelfLink
    init(_ link: ShelfLink) { self.link = link }
    var body: some View {
        NavigationLink(value: ReaderRoute.shelf(link)) {
            Label(link.title, systemImage: link.icon)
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
                Text(title).font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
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
    @EnvironmentObject private var library: ReaderLibrary

    var body: some View {
        content.navigationTitle(link.title).navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private var content: some View {
        switch link {
        case .settings:
            List {
                Section("首页") {
                    Button(action: edit) { Label("自定义首页", systemImage: "slider.horizontal.3") }
                        .accessibilityIdentifier("settings.edit")
                    ShelfButton(.sources)
                }
                Section("书库") {
                    ForEach([ShelfLink.local, .history, .updates, .pictures]) { ShelfButton($0) }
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
                EmptyShelf(icon: "globe", title: "暂无漫画源", text: "当前版本支持本地 PDF，尚未开放网络漫画源。") {
                    ShelfButton(.local)
                }
            }
        case .local:
            let local = library.visible.filter { $0.file != nil }
            if local.isEmpty {
                EmptyShelf(icon: link.icon, title: "书库还是空的", text: "从「文件」中选择一本 PDF 漫画。") {
                    Button("导入漫画", action: pick).accessibilityIdentifier("local.import")
                }
            } else {
                TitleList(books: local, trail: $trail)
                    .toolbar { Button("导入漫画", action: pick) }
            }
        case .history:
            if library.recent.isEmpty {
                EmptyShelf(icon: link.icon, title: "暂无阅读历史", text: "打开漫画后，可以从这里再次找到它。") {
                    ShelfButton(.local)
                }
            } else { TitleList(books: library.recent, trail: $trail) }
        case .updates:
            EmptyShelf(icon: link.icon, title: "暂无更新", text: "这里会显示你关注的连载漫画更新。") { ShelfButton(.sources) }
        case .pictures:
            EmptyShelf(icon: link.icon, title: "暂无图片收藏", text: "阅读时收藏的图片会集中显示在这里。")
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
    var body: some View {
        NavigationLink(value: ReaderRoute.work(book.id)) {
            HStack(spacing: Space.inset) {
                TitleCover(book: book).frame(width: Metric.thumbnail)
                VStack(alignment: .leading, spacing: Space.tight) {
                    Text(book.name).font(ReadingFont.title)
                    Text(book.origin).foregroundStyle(.secondary).font(ReadingFont.metadata)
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

private struct TitleCover: View {
    let book: ShelfTitle
    @State private var thumbnail: UIImage?
    var body: some View {
        Color.clear.aspectRatio(Metric.coverRatio, contentMode: .fit)
            .overlay {
                if let url = book.file {
                    if let thumbnail {
                        Image(uiImage: thumbnail).resizable().scaledToFit()
                    } else {
                        Image(systemName: "doc.richtext").font(.title).foregroundStyle(.secondary)
                            .task(id: url) {
                                let image = await Task.detached(priority: .utility) {
                                    PDFDocument(url: url)?.page(at: 0)?.thumbnail(of: CGSize(width: 360, height: 480), for: .mediaBox)
                                }.value
                                if !Task.isCancelled { thumbnail = image }
                            }
                    }
                } else { CoverArt(sourceKey: book.id.source, comicID: book.id.comic) }
            }
            .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
            .accessibilityHidden(true)
    }
}

struct WorkScreen: View {
    let book: ShelfTitle
    let read: () -> Void
    @EnvironmentObject private var library: ReaderLibrary
    var body: some View {
        ReadingPage { layout in
            VStack(spacing: Space.inset) {
                TitleCover(book: book).frame(width: min(layout.contentWidth, Metric.detailCover))
                Text(book.name).font(ReadingFont.book).accessibilityIdentifier("work.title")
                Text(book.origin).foregroundStyle(.secondary).accessibilityIdentifier("work.origin")
                Button(book.file == nil ? "预览封面" : "开始阅读", action: read)
                    .buttonStyle(.borderedProminent).controlSize(.large)
                    .accessibilityIdentifier("work.open")
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
        }
        .navigationTitle("作品详情")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            let selected = library.isFavorite(book.id)
            Button { library.toggleFavorite(book.id) } label: {
                Label(selected ? "取消收藏" : "加入收藏", systemImage: selected ? "star.fill" : "star")
            }.accessibilityIdentifier("work.favorite")
        }
    }
}

struct DocumentScreen: View {
    let title: ShelfTitle
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            Group {
                if let url = title.file {
                    PDFPages(url: url)
                } else {
                    TitleCover(book: title).padding(Space.section)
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

private struct PDFPages: UIViewRepresentable {
    let url: URL
    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.document = PDFDocument(url: url)
        view.autoScales = true
        return view
    }
    func updateUIView(_ view: PDFView, context: Context) {}
}
