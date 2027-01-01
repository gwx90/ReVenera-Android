import SwiftUI

/// Reads only the current image (or visible strip) from an indexed archive.
/// PDF documents continue to use each platform's native PDFKit view.
struct ComicReader: View {
    let book: ShelfTitle
    let file: URL
    @ObservedObject var library: ReaderLibrary
    var start: PageMark?
    @State private var catalog: ComicIndex?
    @State private var failure = false
    @State private var missing = false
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
            let key = start?.key ?? library.lastKey(book)
            let fallback = start?.page ?? library.lastPage(book)
            do {
                let result = try await Task.detached(priority: .userInitiated) {
                    try ComicFile.index(file, key: key, fallback: fallback)
                }.value
                if !Task.isCancelled {
                    missing = result.missing
                    catalog = result
                }
            } catch { if !Task.isCancelled { failure = true } }
        }
        .alert("上次阅读的页面已移除", isPresented: $missing) {
            Button("好") {}
        } message: { Text("已按之前保存的页码打开最接近的页面。") }
    }
}

private struct ComicPages: View {
    let book: ShelfTitle
    let file: URL
    @ObservedObject var library: ReaderLibrary
    let catalog: ComicIndex
    let chapters: [Int]
    @State private var page: Int
    @State private var lastDisplayed: Int?
    @State private var displayedPair = Set<Int>()
    @State private var jumping = false
    @State private var zoom: CGFloat = 1
    @State private var pending: Int?
    @State private var centered: Int?
    @GestureState private var magnification: CGFloat = 1
    private var scale: CGFloat { min(3, max(1, zoom * magnification)) }
    @ObservedObject private var settings = PreferenceCenter.shared
    private var scope: PreferenceScope { .work(book.savedBook.identity.preferenceID) }
    private var options: ReadingOption { settings.model.options(scope) }
    private var paired: Bool { options.paired == true }
    private var showsPair: Bool { paired && !flow.strip && !flow.vertical }
    private var visiblePages: [Int] {
        showsPair ? catalog.spread(at: page, mirrored: flow.mirrored) : [page]
    }

    private func targetPage(forward: Bool) -> Int {
        if !showsPair { return page + (forward ? 1 : -1) }
        return forward ? page + visiblePages.count : catalog.previousSpread(before: page, chapters: chapters)
    }

    private var flow: ReadingFlow { ReadingFlow(rawValue: options.flow ?? "") ?? .forward }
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
                if flow.strip {
                    strip(in: size.size, scroll: scroll)
                        .id(flow)
                } else { single(in: size.size, scroll: scroll) }
            }
            .simultaneousGesture(MagnificationGesture()
                .updating($magnification) { value, state, _ in state = value }
                .onEnded { zoom = min(3, max(1, zoom * $0)) })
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

    private func single(in size: CGSize, scroll: ScrollViewProxy) -> some View {
        ScrollView([.horizontal, .vertical]) {
            HStack(spacing: 0) {
                ForEach(visiblePages, id: \.self) { index in
                    image(index)
                        .frame(width: size.width * scale / CGFloat(visiblePages.count), height: size.height * scale)
                }
            }
            .environment(\.layoutDirection, .leftToRight)
        }
        .id(page)
        .coordinateSpace(name: "comicStrip")
        .scrollDisabled(scale == 1)
        .simultaneousGesture(DragGesture(minimumDistance: 32).onEnded { value in
            guard scale == 1 else { return }
            let delta = flow.swipe(x: value.translation.width, y: value.translation.height)
            if delta != 0 { seek(targetPage(forward: delta > 0), scroll) }
        })
        .onTapGesture(count: 2) { if options.doubleZoom == true { zoom = zoom == 1 ? 2 : 1 } }
        .onTapGesture { point in
            guard options.turnOnTap == true, scale == 1 else { return }
            let ratio = flow.vertical ? point.y / max(1, size.height) : point.x / max(1, size.width)
            if ratio < 0.3 || ratio > 0.7 {
                let forward = ((ratio > 0.7) != flow.mirrored) != (options.reverseTap == true)
                seek(targetPage(forward: forward), scroll)
            }
        }
        .onPreferenceChange(PageCenters.self) { centers in
            displayedPair = Set(visiblePages.filter { centers[$0]?.loaded == true })
            if centers[page]?.loaded == true { remember(page) }
        }
    }

    private func strip(in size: CGSize, scroll: ScrollViewProxy) -> some View {
        let vertical = flow.vertical
        let width = (vertical ? size.width : size.height * Metric.coverRatio) * scale
        let height = (vertical ? size.width / Metric.coverRatio : size.height) * scale
        let middle = (vertical ? size.height : size.width) / 2
        // Center even the first and last pages on a tall phone or a wide desktop.
        let inset = max(0, middle - (vertical ? height : width) / 2)
        return ScrollView([.horizontal, .vertical]) {
            if vertical {
                LazyVStack(spacing: 0) {
                    stripPages(width: width, height: height)
                }.padding(.vertical, inset)
            } else {
                LazyHStack(spacing: 0) {
                    stripPages(width: width, height: height)
                }.padding(.horizontal, inset)
            }
        }
        .coordinateSpace(name: "comicStrip")
        .environment(\.layoutDirection, .leftToRight)
        .onAppear { centered = nil; seek(page, scroll) }
        .onChange(of: size) { _ in seek(page, scroll) }
        .onChange(of: scale) { _ in seek(page, scroll) }
        .onPreferenceChange(PageCenters.self) { centers in
            func distance(_ center: PageCenter) -> CGFloat {
                abs((vertical ? center.point.y : center.point.x) - middle)
            }
            guard let visible = centers.min(by: { distance($0.value) < distance($1.value) }),
                  pending == nil || pending == visible.key else { return }
            pending = nil
            centered = visible.key
            if page != visible.key { page = visible.key }
            if visible.value.loaded { remember(visible.key) }
        }
    }

    private func stripPages(width: CGFloat, height: CGFloat) -> some View {
        ForEach(catalog.pages.indices, id: \.self) { offset in
            let index = flow.index(at: offset, count: catalog.pages.count)
            image(index)
                .frame(width: width, height: height)
                .id(offset)
        }
    }

    private func image(_ index: Int) -> some View {
        // In paged mode a decoded image can appear without a new geometry
        // preference. Only the selected page may advance progress. Continuous
        // scrolling still relies on the page nearest the viewport center.
        ComicImage(file: file, index: index, page: catalog.pages[index],
                   label: catalog.position(at: index, chapters: chapters),
                   onDisplay: !flow.strip && page == index ? { remember(index) } : nil)
            .id(catalog.pages[index].key)
    }

    private func seek(_ index: Int, _ scroll: ScrollViewProxy) {
        guard catalog.pages.indices.contains(index) else { return }
        page = index
        if flow.strip {
            pending = centered == index ? nil : index
            scroll.scrollTo(flow.index(at: index, count: catalog.pages.count), anchor: .center)
        } else { pending = nil }
    }

    private func remember(_ index: Int) {
        guard index == page, library.book(book.id)?.file == file else { return }
        guard lastDisplayed != index else { return }
        if lastDisplayed == nil || !library.hasRead(book.id) { library.record(book.id) }
        lastDisplayed = index
        library.rememberPage(index, count: catalog.pages.count, in: book, pageKey: catalog.pages[index].key,
                             label: catalog.position(at: index, chapters: chapters))
    }

    @ViewBuilder private func controls(_ scroll: ScrollViewProxy) -> some View {
        let bar = HStack(spacing: Space.related) {
            arrow(left: true, scroll: scroll)
            Button { jumping = true } label: {
                Text(options.showNumber == false ? "章节和页码" : catalog.position(at: page, chapters: chapters))
                    .monospacedDigit().lineLimit(2).multilineTextAlignment(.center)
            }
            .accessibilityIdentifier("comic.position")
            .accessibilityHint("选择章节或页码")
            arrow(left: false, scroll: scroll)
            Menu {
                ForEach(visiblePages, id: \.self) { index in
                    let point = library.mark(book, page: index, key: catalog.pages[index].key,
                                             label: catalog.position(at: index, chapters: chapters))
                    PageStar(library: library, mark: point, showPage: showsPair)
                        .disabled(showsPair ? !displayedPair.contains(index) : lastDisplayed != page)
                }
                Picker("阅读方向", selection: settings.field(scope, \.flow, fallback: ReadingFlow.forward.rawValue)) {
                    ForEach(ReadingFlow.allCases, id: \.self) { Text(LocalizedStringKey($0.rawValue)).tag($0.rawValue) }
                }
                if !flow.strip && !flow.vertical {
                    Toggle("双页显示", isOn: settings.field(scope, \.paired, fallback: false))
                }
                Section("缩放 \(Int(zoom * 100))%") {
                    Button("放大") { zoom = min(3, zoom + 0.25) }.disabled(zoom == 3)
                    Button("缩小") { zoom = max(1, zoom - 0.25) }.disabled(zoom == 1)
                    Button("还原大小") { zoom = 1 }
                }
                Button("重置单本设置") { settings.model.clear(scope) }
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
        let forward = left == flow.mirrored
        let icon = flow.vertical ? (left ? "chevron.up" : "chevron.down") : (left ? "chevron.left" : "chevron.right")
        let key: KeyEquivalent = flow.vertical ? (left ? .upArrow : .downArrow) : (left ? .leftArrow : .rightArrow)
        let target = targetPage(forward: forward)
        return Button { seek(target, scroll) } label: {
            Label(forward ? "下一页" : "上一页", systemImage: icon)
                .frame(minWidth: Metric.target, minHeight: Metric.target)
        }
        .keyboardShortcut(key, modifiers: [])
        .accessibilityIdentifier(forward ? "comic.next" : "comic.previous")
        .disabled(!catalog.pages.indices.contains(target))
    }
}

private struct PageCenter: Equatable {
    let point: CGPoint
    let loaded: Bool
}

private enum PageCenters: PreferenceKey {
    static let defaultValue = [Int: PageCenter]()
    static func reduce(value: inout [Int: PageCenter], nextValue: () -> [Int: PageCenter]) {
        value.merge(nextValue()) { _, newest in newest }
    }
}

// Skip offscreen work before opening an archive. In particular, avoid decoding
// several solid 7z blocks at once during a long flick through the strip.
private actor PageDecoder {
    static let shared = PageDecoder()
    func decode(_ file: URL, key: String) throws -> CGImage {
        try Task.checkCancellation()
        return try ComicFile.image(file, key: key, pixels: 2880)
    }
}

private struct ComicImage: View {
    let file: URL
    let index: Int
    let page: ComicIndex.Page
    let label: String
    let onDisplay: (() -> Void)?
    @State private var image: CGImage?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        Color.clear.overlay {
            if let image {
                Image(image, scale: 1, label: Text(label)).resizable().scaledToFit()
                    .accessibilityIdentifier("comic.page.\(index + 1)")
                    .onAppear(perform: onDisplay)
            } else if failed {
                VStack(spacing: Space.item) {
                    Label("页面加载失败", systemImage: "exclamationmark.triangle")
                    Button("重试") { attempt += 1 }
                }
            } else { ProgressView("加载页面") }
        }
        .background {
            GeometryReader { proxy in
                let frame = proxy.frame(in: .named("comicStrip"))
                Color.clear.preference(key: PageCenters.self, value: [
                    index: PageCenter(point: CGPoint(x: frame.midX, y: frame.midY), loaded: image != nil)
                ])
            }
        }
        .task(id: attempt) {
            guard image == nil else { return }
            failed = false
            do {
                let result = try await PageDecoder.shared.decode(file, key: page.key)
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
