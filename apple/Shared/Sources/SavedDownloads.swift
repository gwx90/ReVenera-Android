import SwiftUI

struct SavedLaunch: Identifiable {
    let id = UUID()
    let book: BrowseBook
    var chapter: BrowseChapter?
    var page: Int?
    var offline = false
}

extension View {
    @ViewBuilder func savedReader(_ selection: Binding<SavedLaunch?>) -> some View {
        #if os(iOS)
        fullScreenCover(item: selection) { launch in SavedReader(launch: launch) }
        #else
        sheet(item: selection) { launch in
            SavedReader(launch: launch)
                .frame(minWidth: 480, idealWidth: 920, minHeight: 420, idealHeight: 720)
        }
        #endif
    }
}

/// Resolve the specific chapter by source + book + volume + chapter, never
/// by list offset. Downloaded chapters are a subset of the online catalog.
private struct SavedReader: View {
    let launch: SavedLaunch
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var sources = SourceStore.shared
    @State private var detail: BrowseDetail?
    @State private var start: BrowseStart?
    @State private var error: SourceFailure?
    @State private var retry = 0

    var body: some View {
        if let detail, let start {
            BrowseReader(detail: detail, start: start, offline: launch.offline)
        } else if let detail {
            SourceSheet(title: "章节") {
                List {
                    Text("当前目录中找不到上次阅读的章节。已保留原进度，请手动选章。")
                        .accessibilityIdentifier("saved.chapter.unavailable")
                    ForEach(detail.chapters.indices, id: \.self) { index in
                        let chapter = detail.chapters[index]
                        Button {
                            let saved = BrowseHistory.shared.value.page(launch.book.identity, chapter: chapter,
                                                                         catalog: launch.offline ? nil : detail.chapters)
                            start = BrowseStart(chapter: index, page: saved)
                        } label: {
                            if chapter.label.isEmpty { Text("第 \(index + 1) 话") }
                            else { Text(chapter.label) }
                        }.accessibilityIdentifier("saved.chapter.\(index)")
                    }
                }
            }
        } else {
            VStack(spacing: Space.item) {
                if let error {
                    BrowseProblem(key: launch.book.key, problem: error) { retry += 1 }
                } else { ProgressView("正在打开" + launch.book.title) }
                Button("关闭") { dismiss() }.keyboardShortcut(.cancelAction)
            }
            .padding(Space.inset)
            .task(id: retry) { await load() }
        }
    }

    private func load() async {
        error = nil
        let book = launch.book
        do {
            let request = SourceRequest(op: launch.offline ? "offlineDetail" : "detail", key: book.key, id: book.id)
            let info: BrowseDetail = try await sources.browse(request, revision: sources.revision(book.key))
            try Task.checkCancellation()
            guard info.book.identity == book.identity, !info.chapters.isEmpty else { throw SourceFailure("incomplete") }
            let history = BrowseHistory.shared.value
            if let selected = launch.chapter {
                guard let index = info.chapters.firstIndex(where: { $0.matches(selected) }) else {
                    throw SourceFailure("stale")
                }
                let position = launch.page ?? history.page(book.identity, chapter: selected,
                                                            catalog: launch.offline ? nil : info.chapters)
                start = BrowseStart(chapter: index, page: position)
            } else {
                do {
                    let saved = try history.resume(in: info, fullCatalog: !launch.offline)
                    start = BrowseStart(chapter: saved.index, page: saved.page)
                } catch let issue as SourceFailure where issue.code == "missing_chapter" {
                    // Show the catalog without opening a page or recording a read.
                    start = nil
                }
            }
            detail = info
        } catch {
            if !Task.isCancelled { self.error = error as? SourceFailure ?? SourceFailure("source_error") }
        }
    }
}

struct FavoriteDownload: View {
    let book: BrowseBook
    @ObservedObject private var source = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var detail: BrowseDetail?

    var body: some View {
        let revision = source.revision(book.key)
        Group {
            if let detail { DownloadSelection(detail: detail) }
            else if let error = job.problem {
                BrowseProblem(key: book.key, problem: error) { load(revision) }
            } else { ProgressView("正在读取章节") }
        }
        .onAppear { load(revision) }
        .onChange(of: revision) { value in detail = nil; load(value) }
        .onDisappear(perform: job.stop)
    }

    private func load(_ revision: Int) {
        let request = SourceRequest(op: "detail", key: book.key, id: book.id)
        job.start({ try await source.browse(request, revision: revision) }) { (value: BrowseDetail) in
            if value.book.identity == book.identity { detail = value }
        }
    }
}

struct DownloadSelection: View {
    let detail: BrowseDetail
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var store = SavedStore.shared
    @StateObject private var job = SourceJob()
    @State private var selection = Set<Int>()

    private var available: [Int] {
        let existing = Set((store.value?.downloads ?? []).filter { $0.book.identity == detail.book.identity }
            .map { [$0.chapter.group, $0.chapter.id] })
        return detail.chapters.indices.filter {
            let chapter = detail.chapters[$0]
            return !existing.contains([chapter.group, chapter.id])
        }
    }

    var body: some View {
        let choices = available
        let positions = choices.filter { selection.contains($0) }
        let chapters = positions.map { detail.chapters[$0] }
        List {
            Section {
                if choices.isEmpty {
                    Label("所有章节已加入下载", systemImage: "checkmark.circle")
                } else {
                    SourcePrimary(title: "下载所选章节（\(chapters.count)）", symbol: "arrow.down.circle") {
                        let request = SourceRequest(op: "enqueue", book: detail.book, chapters: chapters, positions: positions)
                        job.start({ try await store.apply(request) }) { _ in dismiss() }
                    }
                    .disabled(chapters.isEmpty || job.busy)
                    .accessibilityIdentifier("download.confirm")
                    Button(chapters.count == choices.count ? "取消全选" : "全选") {
                        selection = chapters.count == choices.count ? [] : Set(choices)
                    }.accessibilityIdentifier("download.all")
                }
                NavigationLink { SavedDownloads() } label: { Label("下载管理", systemImage: "tray.full") }
                SourceActivity(job: job)
            }
            Section(detail.book.title) {
                ForEach(choices, id: \.self) { index in
                    let chapter = detail.chapters[index]
                    Toggle(chapter.label.isEmpty ? "第 \(index + 1) 话" : chapter.label,
                           isOn: Binding(get: { selection.contains(index) }, set: { selected in
                        if selected { selection.insert(index) } else { selection.remove(index) }
                    })).accessibilityIdentifier("download.chapter.\(index)")
                }
            }
        }
        .onAppear { if choices.count == 1 { selection = Set(choices) } }
    }
}

struct SavedDownloads: View {
    @ObservedObject private var store = SavedStore.shared
    @ObservedObject private var sources = SourceStore.shared
    @State private var reading: SavedLaunch?
    @State private var removing: SavedDownload?

    var body: some View {
        List {
            SavedStatus()
            if let library = store.value {
                let active = library.downloads.filter { !$0.complete }
                let ready = library.downloads.filter(\.complete)
                if !active.isEmpty {
                    Section("下载队列") { ForEach(active) { job in row(job) } }
                }
                if !ready.isEmpty {
                    Section("可离线阅读") { ForEach(ready) { job in row(job) } }
                }
                if library.downloads.isEmpty {
                    Label("还没有下载", systemImage: "arrow.down.circle")
                    Text("从作品详情选择要离线阅读的章节。").foregroundStyle(.secondary)
                }
                Section {
                    LabeledContent("下载占用", value: bytes(library.downloads.reduce(0) { $0 + $1.bytes }))
                    Button("清除缓存（" + bytes(library.cacheBytes) + "）") {
                        store.send(SourceRequest(op: "clearCache"))
                    }.accessibilityIdentifier("download.clearCache")
                } footer: {
                    Text("清除内存中的图片缓存，保留下载、书库与图片收藏。")
                }
            }
        }
        .navigationTitle("下载管理")
        .onAppear { if store.value != nil { store.send(SourceRequest(op: "library")) } }
        .savedReader($reading)
        .alert(item: $removing) { job in
            let title = job.complete ? "删除离线章节" : "取消下载"
            return Alert(title: Text(title + "？"), message: Text(job.book.title + " · " + job.chapter.label),
                         primaryButton: .destructive(Text(title)) { store.send(job.command("cancelDownload")) },
                         secondaryButton: .cancel(Text("保留")))
        }
    }

    private func bytes(_ count: Int) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(count), countStyle: .file)
    }

    private func row(_ job: SavedDownload) -> some View {
        VStack(alignment: .leading, spacing: Space.related) {
            Text(job.book.title).font(ReadingFont.title)
            Text(job.chapter.label + " · " + (sources.state?.item(job.book.key)?.name ?? job.book.key)).font(ReadingFont.metadata).foregroundStyle(.secondary)
            if !job.complete {
                if job.total > 0 {
                    ProgressView(value: Double(job.done), total: Double(job.total))
                        .accessibilityLabel("已下载 \(job.done) / \(job.total) 页")
                }
                Text(status(job)).foregroundStyle(.secondary)
            }
            HStack(spacing: Space.item) {
                if job.complete {
                    Button {
                        reading = SavedLaunch(book: job.book, chapter: job.chapter, offline: true)
                    } label: { Label("离线阅读", systemImage: "book") }
                    .accessibilityIdentifier("download.read." + job.book.key + "." + job.book.id + "." + job.chapter.id)
                } else if job.status == "queued" {
                    Button("暂停") { store.send(job.command("pause")) }
                    if !store.running.contains(job.job) {
                        Button("优先下载") { store.send(job.command("prioritize")) }
                    }
                } else {
                    Button(job.status == "paused" ? "继续下载" : "重试") { store.send(job.command("resume")) }
                }
                Spacer()
                Button(role: .destructive) { removing = job } label: {
                    Label(job.complete ? "删除离线章节" : "取消下载", systemImage: "trash")
                }.labelStyle(.iconOnly).frame(minWidth: Metric.target, minHeight: Metric.target)
            }.buttonStyle(.borderless)
        }
        .padding(.vertical, Space.related)
    }

    private func status(_ job: SavedDownload) -> String {
        let suffix = job.total > 0 ? " · \(job.done) / \(job.total) 页" : ""
        switch job.status {
        case "paused": return "已暂停" + suffix
        case "failed": return SourceFailure(job.error).message + suffix
        default: return (store.running.contains(job.job) ? "下载中" : "等待下载") + suffix
        }
    }
}
