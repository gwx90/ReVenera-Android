import SwiftUI
import ReVeneraCore

struct BrowseStart: Identifiable {
    let id = UUID()
    // A nil chapter opens the thumbnail gallery without recording a read.
    let chapter: Int?
    let page: Int
}

struct BrowseDetailPage: View {
    let identity: BrowseIdentity
    @ObservedObject private var store = SourceStore.shared
    @State private var detail: BrowseDetail?
    @State private var loaded: Int?
    @State private var issue: SourceFailure?
    @State private var lane = UUID().uuidString
    @State private var reading: BrowseStart?

    var body: some View {
        let revision = store.revision(identity.source)
        Group {
            if let source = store.state?.item(identity.source), source.enabled {
                if store.expired.contains(identity.source) {
                    BrowseProblem(key: identity.source, problem: SourceFailure("login_expired"), retry: retry)
                } else if loaded == revision, let detail {
                    BrowseDetailContent(detail: detail, source: source, revision: revision, reading: $reading)
                } else if loaded == revision, let issue {
                    BrowseProblem(key: identity.source, problem: issue, retry: retry)
                } else {
                    ProgressView("正在加载详情")
                        .task(id: revision) { await fetch(revision) }
                }
            } else {
                Text("漫画源已停用或删除。")
            }
        }
        .navigationTitle("作品详情")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .fullScreenCover(item: $reading) { start in
            if let detail { BrowseReader(detail: detail, start: start) }
        }
        #else
        .sheet(item: $reading) { start in
            if let detail {
                BrowseReader(detail: detail, start: start)
                    .frame(minWidth: 480, idealWidth: 920, minHeight: 420, idealHeight: 720)
            }
        }
        #endif
    }

    private func retry() { loaded = nil }

    private func fetch(_ revision: Int) async {
        do {
            let request = SourceRequest(op: "detail", key: identity.source, id: identity.comic, lane: lane)
            let result: BrowseDetail = try await store.browse(request, revision: revision)
            guard result.book.identity == identity else { throw SourceFailure("wrong_source") }
            let history = BrowseHistory.shared
            if !history.value.privateReading { history.value.link(result.book) }
            detail = result
            issue = nil
        } catch {
            guard !Task.isCancelled else { return }
            detail = nil
            issue = error as? SourceFailure ?? SourceFailure("source_error")
        }
        loaded = revision
    }
}

private struct BrowseDetailContent: View {
    let detail: BrowseDetail
    let source: ManagedSource
    let revision: Int
    @Binding var reading: BrowseStart?
    @ObservedObject private var history = BrowseHistory.shared
    @State private var group: String?
    @State private var reverse = PreferenceCenter.shared.model.reverse
    @ObservedObject private var settings = PreferenceCenter.shared
    @Environment(\.dynamicTypeSize) private var type

    private var book: BrowseBook { detail.book }

    var body: some View {
        let point = history.value.target(in: detail)
        let last = point.kind == .resumed ? Int(point.index) : nil
        let unavailable = point.kind == .missing && history.value.hasRead(book.identity)
        List {
            Section {
                if type.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: Space.item) { cover; metadata }
                } else {
                    HStack(alignment: .top, spacing: Space.inset) { cover; metadata }
                }
                if !detail.description.isEmpty {
                    Text(detail.description).textSelection(.enabled)
                }
                if !book.tags.isEmpty { tags }
                if unavailable {
                    Text("当前目录中找不到上次阅读的章节。已保留原进度，请手动选章。")
                        .accessibilityIdentifier("browse.chapter.unavailable")
                } else if detail.chapters.indices.contains(Int(point.index)) {
                    if let last {
                        Text("上次读到 \(detail.chapters[last].label) · 第 \(ReaderPage.number(Int(point.page))) 页")
                            .font(ReadingFont.metadata).foregroundStyle(.secondary)
                    }
                    SourcePrimary(title: last == nil ? "开始阅读" : "继续阅读", symbol: "book") {
                        reading = BrowseStart(chapter: Int(point.index), page: Int(point.page))
                    }
                        .accessibilityIdentifier("browse.read")
                }
            }
            SavedActions(detail: detail)
            if detail.chapters.count > 1 || (unavailable && !detail.chapters.isEmpty) { chapters(last: last) }
            if !detail.thumbnails.isEmpty { thumbnails }
            let comments = detail.comments.filter { !settings.model.excludes($0, comments: true) }
            if !comments.isEmpty {
                Section("评论") {
                    ForEach(comments.indices, id: \.self) { index in
                        Text(comments[index]).textSelection(.enabled)
                    }
                }
            }
            let related = BrowseBook.visible(detail.related.filter { $0.key == source.key && $0.id != book.id },
                                             blocked: settings.model.blockedWords)
            if !related.isEmpty {
                Section("相关推荐") {
                    ForEach(related, id: \.identity) { item in
                        BrowseBookRow(book: item, revision: revision)
                    }
                }
            }
        }
    }

    private var cover: some View {
        BrowsePicture(key: source.key, reference: book.cover, revision: revision)
            .frame(width: Metric.wideReadingCover, height: Metric.wideReadingCover / Metric.coverRatio)
            .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
            .accessibilityLabel(book.title + "封面")
    }

    private var metadata: some View {
        VStack(alignment: .leading, spacing: Space.related) {
            Text(book.title).font(ReadingFont.heading).accessibilityAddTraits(.isHeader).textSelection(.enabled)
                .accessibilityIdentifier("browse.detail.title." + book.key + "." + book.id)
            Text(source.name).font(ReadingFont.metadata).foregroundStyle(.secondary)
            if !detail.author.isEmpty { Text(detail.author).textSelection(.enabled) }
            if !book.subtitle.isEmpty && book.subtitle != detail.author { Text(book.subtitle) }
            if !detail.rating.isEmpty {
                Label(detail.rating, systemImage: "star.fill").accessibilityLabel("评分 " + detail.rating)
            }
        }
    }

    private var tags: some View {
        let entries = detail.displayTags
        return ScrollView(.horizontal) {
            HStack(spacing: Space.related) {
                ForEach(entries.indices, id: \.self) { index in
                    let tag = entries[index]
                    if source.search || detail.tagTarget == true {
                        NavigationLink {
                            BrowseTagResults(key: source.key, tag: tag.label, request: detail.target(for: tag),
                                             scriptDigest: source.scriptDigest)
                        } label: { Text(tag.label) }
                            .buttonStyle(.bordered)
                            .accessibilityLabel("搜索标签 " + tag.label)
                            .accessibilityIdentifier("browse.detail.tag." + String(index))
                    } else {
                        Text(tag.label).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    private func chapters(last: Int?) -> some View {
        let current = group ?? last.map { detail.chapters[$0].group } ?? detail.groups.first ?? ""
        let indices = detail.chapters.indices.filter { detail.chapters[$0].group == current }
        let pages = history.value.chapterPages(in: detail)
        return Section("章节") {
            if detail.groups.count > 1 {
                Picker("分组", selection: Binding(get: { current }, set: { group = $0 })) {
                    ForEach(detail.groups, id: \.self) { group in
                        Text(group.isEmpty ? "未分组" : group).tag(group)
                    }
                }.pickerStyle(.menu).accessibilityIdentifier("browse.group")
            }
            if indices.count > 1 { Toggle("倒序显示", isOn: $reverse) }
            ForEach(reverse ? Array(indices.reversed()) : indices, id: \.self) { index in
                let chapter = detail.chapters[index]
                Button { read(index) } label: {
                    ChapterPositionLabel(title: chapter.title, index: index, page: pages[index], latest: last == index)
                }.accessibilityIdentifier("browse.chapter.\(index)")
            }
        }
    }

    private var thumbnails: some View {
        Section("预览") {
            ScrollView(.horizontal) {
                LazyHStack(spacing: Space.related) {
                    ForEach(detail.thumbnails.indices, id: \.self) { index in
                        Button { reading = BrowseStart(chapter: nil, page: index) } label: {
                            BrowsePicture(key: source.key, reference: detail.thumbnails[index], revision: revision)
                                .frame(width: Metric.wideThumbnail, height: Metric.readingCover)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("预览图 \(index + 1)")
                    }
                }
            }
        }
    }

    private func read(_ index: Int) {
        let point = history.value.target(in: detail, selected: index)
        guard point.kind == .manual else { return }
        reading = BrowseStart(chapter: Int(point.index), page: Int(point.page))
    }
}

struct ChapterPositionLabel: View {
    let title: String
    let index: Int
    let page: Int?
    var latest = false

    var body: some View {
        HStack(spacing: Space.item) {
            if title.isEmpty { Text("第 \(index + 1) 话") }
            else { Text(title) }
            if let page {
                Spacer()
                if latest { Image(systemName: "bookmark.fill").accessibilityLabel("上次阅读") }
                Text("第 \(ReaderPage.number(page)) 页").font(ReadingFont.metadata).foregroundStyle(.secondary)
            }
        }
    }
}
