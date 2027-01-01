import SwiftUI

/// Reads only the current image (or visible strip) from an indexed archive.
/// PDF documents continue to use each platform's native PDFKit view.
struct ComicReader: View {
    let book: ShelfTitle
    let file: URL
    @ObservedObject var library: ReaderLibrary
    @State private var catalog: ComicIndex?
    @State private var failure = false
    @State private var attempt = 0

    var body: some View {
        Group {
            if let catalog {
                ComicPages(book: book, file: file, library: library, catalog: catalog)
            } else if failure {
                VStack(spacing: Space.item) {
                    Label("无法读取目录，请检查书库副本。", systemImage: "exclamationmark.triangle")
                    Button("重试") { attempt += 1 }
                }
            } else { ProgressView("正在读取目录") }
        }
        .task(id: attempt) {
            guard catalog == nil else { return }
            failure = false
            let key = library.lastKey(book)
            let fallback = library.lastPage(book)
            do {
                let result = try await Task.detached(priority: .userInitiated) {
                    try ComicFile.index(file, key: key, fallback: fallback)
                }.value
                if !Task.isCancelled { catalog = result }
            } catch { if !Task.isCancelled { failure = true } }
        }
    }
}

private enum ReadingFlow: String, CaseIterable {
    case forward = "从左向右翻页", reversed = "从右向左翻页", continuous = "上下滚动"
}

private struct ComicPages: View {
    let book: ShelfTitle
    let file: URL
    @ObservedObject var library: ReaderLibrary
    let catalog: ComicIndex
    let chapters: [Int]
    @State private var page: Int
    @State private var recorded = false
    @State private var jumping = false
    @State private var zoom: CGFloat = 1
    @State private var pending: Int?
    @AppStorage("comic.readingFlow") private var flow = ReadingFlow.forward
    @Environment(\.opaqueControls) private var opaque

    init(book: ShelfTitle, file: URL, library: ReaderLibrary, catalog: ComicIndex) {
        self.book = book
        self.file = file
        self.library = library
        self.catalog = catalog
        chapters = catalog.chapters
        _page = State(initialValue: catalog.resume)
    }

    var body: some View {
        ScrollViewReader { scroll in
            GeometryReader { size in
                if flow == .continuous {
                    ScrollView([.horizontal, .vertical]) {
                        LazyVStack(spacing: 0) {
                            ForEach(catalog.pages.indices, id: \.self) { index in
                                image(index)
                                    .frame(width: size.size.width * zoom, height: size.size.width * 1.38 * zoom)
                                    .id(index)
                            }
                        }
                    }
                    .coordinateSpace(name: "comicStrip")
                    .onAppear { seek(page, scroll) }
                    .onChange(of: size.size) { _ in seek(page, scroll) }
                    .onChange(of: zoom) { _ in seek(page, scroll) }
                    .onPreferenceChange(PageCenters.self) { centers in
                        let middle = size.size.height / 2
                        guard let visible = centers.min(by: {
                            abs($0.value.y - middle) < abs($1.value.y - middle)
                        }), pending == nil || pending == visible.key else { return }
                        pending = nil
                        if page != visible.key { page = visible.key }
                        if visible.value.loaded { remember(visible.key) }
                    }
                } else {
                    ScrollView([.horizontal, .vertical]) {
                        image(page)
                            .frame(width: size.size.width * zoom, height: size.size.height * zoom)
                    }
                    .id(page)
                    .scrollDisabled(zoom == 1)
                    .simultaneousGesture(DragGesture(minimumDistance: 32).onEnded { value in
                        guard zoom == 1, abs(value.translation.width) > abs(value.translation.height) else { return }
                        let next = (value.translation.width < 0) != (flow == .reversed)
                        seek(page + (next ? 1 : -1), scroll)
                    })
                    .onPreferenceChange(PageCenters.self) { centers in
                        if centers[page]?.loaded == true { remember(page) }
                    }
                }
            }
            .simultaneousGesture(MagnificationGesture().onEnded { zoom = min(3, max(1, zoom * $0)) })
            .background(ReadingColors.page)
            .safeAreaInset(edge: .bottom) {
                controls(scroll).padding(.horizontal, Space.item).padding(.vertical, Space.related)
            }
            .sheet(isPresented: $jumping) {
                ChapterChooser(catalog: catalog, chapters: chapters, page: page) {
                    seek($0, scroll)
                    jumping = false
                }
            }
        }
    }

    private func image(_ index: Int) -> some View {
        ComicImage(file: file, index: index, page: catalog.pages[index],
                   label: catalog.position(at: index, chapters: chapters))
            .id(catalog.pages[index].key)
    }

    private func seek(_ index: Int, _ scroll: ScrollViewProxy) {
        guard catalog.pages.indices.contains(index) else { return }
        page = index
        if flow == .continuous {
            pending = index
            scroll.scrollTo(index, anchor: .center)
        } else { pending = nil }
    }

    private func remember(_ index: Int) {
        guard index == page, library.book(book.id) == book else { return }
        if !recorded {
            recorded = true
            library.record(book.id)
        }
        library.rememberPage(index, count: catalog.pages.count, in: book, pageKey: catalog.pages[index].key,
                             label: catalog.position(at: index, chapters: chapters))
    }

    @ViewBuilder private func controls(_ scroll: ScrollViewProxy) -> some View {
        let bar = HStack(spacing: Space.related) {
            arrow(left: true, scroll: scroll)
            Button { jumping = true } label: {
                Text(catalog.position(at: page, chapters: chapters))
                    .monospacedDigit().lineLimit(2).multilineTextAlignment(.center)
            }
            .accessibilityIdentifier("comic.position")
            .accessibilityHint("选择章节或页码")
            arrow(left: false, scroll: scroll)
            Menu {
                Picker("阅读方向", selection: $flow) {
                    ForEach(ReadingFlow.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
                Section("缩放 \(Int(zoom * 100))%") {
                    Button("放大") { zoom = min(3, zoom + 0.25) }.disabled(zoom == 3)
                    Button("缩小") { zoom = max(1, zoom - 0.25) }.disabled(zoom == 1)
                    Button("还原大小") { zoom = 1 }
                }
                Button("章节和页码") { jumping = true }
            } label: { Label("阅读设置", systemImage: "textformat.size") }
            .accessibilityIdentifier("comic.settings")
        }
        .buttonStyle(.borderless).labelStyle(.iconOnly)
        .padding(.horizontal, Space.item).frame(minHeight: Metric.target)
        #if compiler(>=6.2)
        if #available(iOS 26, macOS 26, *), !opaque {
            bar.glassEffect(.regular, in: Capsule())
        } else { bar.readingSurface() }
        #else
        bar.readingSurface()
        #endif
    }

    private func arrow(left: Bool, scroll: ScrollViewProxy) -> some View {
        let forward = left == (flow == .reversed)
        let target = page + (forward ? 1 : -1)
        return Button { seek(target, scroll) } label: {
            Label(forward ? "下一页" : "上一页", systemImage: left ? "chevron.left" : "chevron.right")
                .frame(minWidth: Metric.target, minHeight: Metric.target)
        }
        .keyboardShortcut(left ? .leftArrow : .rightArrow, modifiers: [])
        .accessibilityIdentifier(forward ? "comic.next" : "comic.previous")
        .disabled(!catalog.pages.indices.contains(target))
    }
}

private struct PageCenter: Equatable {
    let y: CGFloat
    let loaded: Bool
}

private enum PageCenters: PreferenceKey {
    static let defaultValue = [Int: PageCenter]()
    static func reduce(value: inout [Int: PageCenter], nextValue: () -> [Int: PageCenter]) {
        value.merge(nextValue()) { _, newest in newest }
    }
}

private struct ComicImage: View {
    let file: URL
    let index: Int
    let page: ComicIndex.Page
    let label: String
    @State private var image: CGImage?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        Color.clear.overlay {
            if let image {
                Image(image, scale: 1, label: Text(label)).resizable().scaledToFit()
                    .accessibilityIdentifier("comic.page.\(index + 1)")
            } else if failed {
                VStack(spacing: Space.item) {
                    Label("页面加载失败", systemImage: "exclamationmark.triangle")
                    Button("重试") { attempt += 1 }
                }
            } else { ProgressView("加载页面") }
        }
        .background {
            GeometryReader { proxy in
                Color.clear.preference(key: PageCenters.self, value: [
                    index: PageCenter(y: proxy.frame(in: .named("comicStrip")).midY, loaded: image != nil)
                ])
            }
        }
        .task(id: attempt) {
            guard image == nil else { return }
            failed = false
            do {
                let result = try await Task.detached(priority: .userInitiated) {
                    try ComicFile.image(file, key: page.key, pixels: 2880)
                }.value
                if !Task.isCancelled { image = result }
            } catch { if !Task.isCancelled { failed = true } }
        }
        .onDisappear { image = nil }
    }
}

private struct ChapterChooser: View {
    let catalog: ComicIndex
    let chapters: [Int]
    let page: Int
    let select: (Int) -> Void
    @State private var number = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section("全书共 \(catalog.pages.count) 页") {
                    HStack {
                        TextField("输入页码", text: $number)
                            #if os(iOS)
                            .keyboardType(.numberPad)
                            #endif
                        Button("前往") { if let target { select(target) } }.disabled(target == nil)
                    }
                }
                Section("章节") {
                    ForEach(chapters, id: \.self) { index in
                        Button { select(index) } label: {
                            HStack {
                                let name = catalog.pages[index].heading
                                Text(name.isEmpty ? "正文" : name)
                                Spacer()
                                if index == chapters.last(where: { $0 <= page }) {
                                    Image(systemName: "checkmark").accessibilityLabel("当前章节")
                                }
                                Text("第 \(index + 1) 页").foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle("章节和页码")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 400)
        #endif
    }

    private var target: Int? {
        guard let value = Int(number), value > 0, value <= catalog.pages.count else { return nil }
        return value - 1
    }
}
