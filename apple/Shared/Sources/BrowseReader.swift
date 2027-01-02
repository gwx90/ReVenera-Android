import SwiftUI
import ReVeneraCore

/// Only the displayed page advances progress. A failed or superseded image
/// leaves the user's last successfully opened page untouched.
struct BrowseReader: View {
    let detail: BrowseDetail
    let offline: Bool
    @State private var visit = UUID()
    @State private var recordedRead = false
    @State private var displayed: String?
    @ObservedObject private var store = SourceStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @Environment(\.dismiss) private var dismiss
    @Environment(\.opaqueControls) private var opaque
    @State private var chapter: Int?
    @State private var page: Int
    @State private var references = [String]()
    @State private var completed: Request?
    @State private var problem: SourceFailure?
    @State private var retry = 0
    @State private var zoom: CGFloat = 1
    @GestureState private var magnification: CGFloat = 1
    @State private var lane = UUID().uuidString
    @State private var jumping = false
    @State private var jumpTarget = 0
    @State private var openLastPage = false
    @State private var hidden = false

    private struct Request: Equatable {
        let revision, attempt: Int
        let chapter: Int?
    }

    init(detail: BrowseDetail, start: BrowseStart, offline: Bool = false) {
        self.offline = offline
        self.detail = detail
        _chapter = State(initialValue: start.chapter)
        _page = State(initialValue: start.page)
    }

    private var scale: CGFloat { min(6, max(1, zoom * magnification)) }
    @ObservedObject private var preferences = PreferenceCenter.shared
    private var book: BrowseBook { detail.book }
    private var options: ReadingOption { preferences.model.options(.work(book.identity.preferenceID)) }
    private var flow: ReadingFlow { ReadingFlow(rawValue: options.flow ?? "") ?? .forward }
    private var heading: String {
        guard let chapter else { return "预览" }
        let label = detail.chapters[chapter].label
        return label.isEmpty ? book.title : label
    }

    var body: some View {
        let request = Request(revision: offline ? 0 : store.revision(book.key), attempt: retry, chapter: chapter)
        NavigationStack {
            Group {
                if !offline && store.state?.item(book.key)?.enabled != true {
                    Text("漫画源已停用或删除。")
                } else if !offline && store.expired.contains(book.key) {
                    BrowseProblem(key: book.key, problem: SourceFailure("login_expired")) { retry += 1 }
                } else if completed != request {
                    ProgressView("正在加载章节").task(id: request) { await load(request) }
                } else if let problem {
                    BrowseProblem(key: book.key, problem: problem) { retry += 1 }
                } else if references.indices.contains(page) {
                    // The scroll view can extend underneath a safe-area inset.
                    // Give the content gesture and the controls separate hit regions.
                    VStack(spacing: 0) {
                        pageImage(request)
                            .clipped()
                            .contentShape(Rectangle())
                        if !hidden {
                            controls.padding(.horizontal, Space.item).padding(.vertical, Space.related)
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(ReadingColors.page)
            .navigationTitle(heading)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(hidden ? .hidden : .visible, for: .navigationBar)
            #endif
            .toolbar {
                if let chapter, completed == request, problem == nil, references.indices.contains(page),
                   displayed == references[page] {
                    ToolbarItem(placement: .primaryAction) {
                        PictureStar(book: book, chapter: detail.chapters[chapter], page: page, url: references[page])
                    }
                }
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }.keyboardShortcut(.cancelAction)
                        .accessibilityIdentifier("browse.close")
                }
            }
        }
        .onChange(of: request) { _ in hidden = false; jumping = false }
        .sheet(isPresented: $jumping) {
            SourceSheet(title: "章节和页码") { chooser }
        }
    }

    private func pageImage(_ request: Request) -> some View {
        let index = page
        let label = "\(heading) · 第 \(ReaderPage.number(index)) / \(references.count) 页"
        return GeometryReader { size in
            ScrollView([.horizontal, .vertical]) {
                BrowsePicture(key: book.key, reference: references[index], revision: request.revision,
                              page: true, label: label) {
                    guard let episode = request.chapter, completed == request, page == index,
                          offline || store.revision(book.key) == request.revision else { return }
                    displayed = references[index]
                    guard !history.value.privateReading else { return }
                    if !recordedRead {
                        recordedRead = true
                        SavedStore.shared.send(book.readRequest(visit: visit))
                    }
                    history.value.record(book.identity, chapter: detail.chapters[episode], page: index,
                                         total: references.count, title: book.title)
                }
                .id(index)
                .frame(width: size.size.width * scale, height: size.size.height * scale)
            }
            .contentShape(Rectangle())
            .simultaneousGesture(MagnificationGesture()
                .updating($magnification) { value, state, _ in state = value }
                .onEnded { zoom = min(6, max(1, zoom * $0)) })
            .simultaneousGesture(DragGesture(minimumDistance: 48).onEnded { gesture in
                guard scale == 1 else { return }
                let delta = flow.vertical ? gesture.translation.height : gesture.translation.width
                let other = flow.vertical ? gesture.translation.width : gesture.translation.height
                guard abs(delta) > abs(other) else { return }
                move((delta < 0) != flow.mirrored ? 1 : -1)
            })
            .onTapGesture(count: 2) { if options.doubleZoom == true { zoom = zoom == 1 ? 2 : 1 } }
            .onTapGesture { point in
                let ratio = flow.vertical ? point.y / max(1, size.size.height) : point.x / max(1, size.size.width)
                if options.turnOnTap == true, scale == 1, ratio < 0.3 || ratio > 0.7 {
                    move(((ratio > 0.7) != flow.mirrored) != (options.reverseTap == true) ? 1 : -1)
                } else { hidden.toggle() }
            }
        }
    }

    @ViewBuilder private var controls: some View {
        let bar = HStack(spacing: Space.related) {
            Button { move(-1) } label: {
                Label("上一页", systemImage: "chevron.left")
                    .frame(minWidth: Metric.target, minHeight: Metric.target)
                    .contentShape(Rectangle())
            }
                .disabled(pageTarget(-1) == nil)
                .keyboardShortcut(.leftArrow, modifiers: [])
                .accessibilityIdentifier("browse.previous")
            Button { jumpTarget = page; jumping = true } label: {
                Text(options.showNumber == false ? "章节" : "\(ReaderPage.number(page)) / \(references.count)").monospacedDigit()
                    .frame(minWidth: Metric.target, minHeight: Metric.target)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("第 \(ReaderPage.number(page)) 页，共 \(references.count) 页")
            .accessibilityHint("选择章节或页码")
            .accessibilityIdentifier("browse.position")
            Button { move(1) } label: {
                Label("下一页", systemImage: "chevron.right")
                    .frame(minWidth: Metric.target, minHeight: Metric.target)
                    .contentShape(Rectangle())
            }
                .disabled(pageTarget(1) == nil)
                .keyboardShortcut(.rightArrow, modifiers: [])
                .accessibilityIdentifier("browse.next")
            Menu {
                if detail.chapters.count > 1 && chapter != nil {
                    Button("上一话") { changeChapter(-1) }.disabled(adjacent(-1) == nil)
                    Button("下一话") { changeChapter(1) }.disabled(adjacent(1) == nil)
                }
                Button("章节和页码") { jumpTarget = page; jumping = true }
                Section("缩放 \(Int(zoom * 100))%") {
                    Button("放大") { zoom = min(6, zoom + 0.5) }.disabled(zoom >= 6)
                    Button("缩小") { zoom = max(1, zoom - 0.5) }.disabled(zoom <= 1)
                    Button("还原大小") { zoom = 1 }
                }
            } label: {
                Label("阅读设置", systemImage: "textformat.size")
                    .frame(minWidth: Metric.target, minHeight: Metric.target)
                    .contentShape(Rectangle())
            }
        }
        .buttonStyle(.borderless).labelStyle(.iconOnly)
        .padding(.horizontal, Space.related).frame(minHeight: Metric.target)
        #if compiler(>=6.2)
        if #available(iOS 26, macOS 26, *), !opaque {
            bar.glassEffect(.regular, in: Capsule())
        } else { bar.readingSurface() }
        #else
        bar.readingSurface()
        #endif
    }

    private var chooser: some View {
        List {
            if !references.isEmpty {
                Section("页码") {
                    Stepper("第 \(ReaderPage.number(jumpTarget)) 页", value: $jumpTarget, in: 0...(references.count - 1))
                    Button("前往所选页") { page = jumpTarget; zoom = 1; jumping = false }
                }
            }
            if chapter != nil {
                let pages = history.value.chapterPages(in: detail, fullCatalog: !offline)
                Section("章节") {
                    ForEach(detail.chapters.indices, id: \.self) { index in
                        Button {
                            let point = history.value.target(in: detail, fullCatalog: !offline, selected: index)
                            guard point.kind == .manual else { return }
                            chapter = Int(point.index)
                            page = Int(point.page)
                            openLastPage = false
                            zoom = 1
                            jumping = false
                        } label: {
                            ChapterPositionLabel(title: detail.chapters[index].label, index: index, page: pages[index])
                        }.accessibilityIdentifier("browse.choose.\(index)")
                    }
                }
            }
        }
    }

    private func load(_ request: Request) async {
        do {
            let urls: [String]
            if let index = request.chapter {
                guard detail.chapters.indices.contains(index) else { throw SourceFailure("stale") }
                let episode = detail.chapters[index]
                let query = SourceRequest(op: offline ? "offlinePages" : "pages", key: book.key, id: book.id,
                                          chapter: .id(episode.id),
                                          group: episode.group, lane: lane)
                let pages: BrowsePages = try await store.browse(query, revision: request.revision)
                urls = pages.images
            } else {
                urls = detail.thumbnails
            }
            guard !urls.isEmpty else { throw SourceFailure("source_error") }
            guard !Task.isCancelled else { return }
            page = ReaderPage.clamped(openLastPage ? urls.count : page, count: urls.count)
            openLastPage = false
            references = urls
            problem = nil
        } catch {
            guard !Task.isCancelled else { return }
            problem = error as? SourceFailure ?? SourceFailure("source_error")
        }
        completed = request
        hidden = false
    }

    private func adjacent(_ distance: Int) -> Int? {
        chapter.flatMap { detail.adjacent(to: $0, by: distance) }
    }

    private func changeChapter(_ distance: Int) {
        guard let target = adjacent(distance) else { return }
        chapter = target
        openLastPage = distance < 0
        page = 0
        zoom = 1
    }

    private func pageTarget(_ distance: Int) -> Int? {
        ReaderPage.step(from: page, count: references.count, by: distance,
                        canPrevious: distance < 0 && adjacent(-1) != nil, canNext: distance > 0 && adjacent(1) != nil)
    }

    private func move(_ distance: Int) {
        guard let target = pageTarget(distance) else { return }
        if references.indices.contains(target) {
            page = target
            zoom = 1
        } else {
            changeChapter(target < 0 ? -1 : 1)
        }
    }
}
