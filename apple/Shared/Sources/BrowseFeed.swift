import SwiftUI

/// Metadata and content can fail independently for each source in a search.
struct BrowseCapabilities<Content: View>: View {
    let source: ManagedSource
    var kind: BrowseKind = .search
    var channel: String?
    @ViewBuilder let content: (BrowseInfo, Int) -> Content
    @ObservedObject private var store = SourceStore.shared
    @State private var info: BrowseInfo?
    @State private var completed: Query?
    @State private var issue: SourceFailure?
    @State private var retry = 0
    @State private var lane = UUID().uuidString

    private struct Query: Equatable {
        let key: String
        let kind: BrowseKind
        let channel: String?
        let revision: Int
        let retry: Int
    }

    var body: some View {
        let query = Query(key: source.key, kind: kind, channel: channel,
                          revision: store.revision(source.key), retry: retry)
        if store.expired.contains(source.key) {
            BrowseProblem(key: source.key, problem: SourceFailure("login_expired")) { retry += 1 }
        } else if completed == query, let info {
            content(info, query.revision)
        } else if completed == query, let issue {
            BrowseProblem(key: source.key, problem: issue) { retry += 1 }
        } else {
            ProgressView("正在读取" + source.name)
                .task(id: query) {
                    do {
                        let request = SourceRequest(op: "browseInfo", key: source.key, kind: kind.rawValue,
                                                    channel: channel, lane: lane)
                        let response: BrowseInfo = try await store.browse(request, revision: query.revision)
                        guard !Task.isCancelled else { return }
                        info = response
                        issue = nil
                    } catch {
                        guard !Task.isCancelled else { return }
                        info = nil
                        issue = error as? SourceFailure ?? SourceFailure("source_error")
                    }
                    completed = query
                }
        }
    }
}

struct BrowseFeed: View {
    let source: ManagedSource
    let revision: Int
    let kind: BrowseKind
    var keyword = ""
    var channel = ""
    var filters = [BrowseFilter]()
    var initialOptions = [String]()
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var selections = [Int: String]()
    @State private var language = PreferenceCenter.shared.model.filterLanguage
    @ObservedObject private var settings = PreferenceCenter.shared
    @State private var listing = BrowseListing()
    @State private var lane = UUID().uuidString

    private func option(_ index: Int) -> String {
        let initial = initialOptions.indices.contains(index) && !initialOptions[index].isEmpty ? initialOptions[index] : nil
        return filters[index].selected(selections[index] ?? initial)
    }

    private var query: BrowseQuery {
        let options = filters.isEmpty ? initialOptions : filters.indices.map(option)
        return BrowseQuery(key: source.key, revision: revision, kind: kind, keyword: keyword,
                           channel: channel, options: options, language: language)
    }

    var body: some View {
        let current = query
        Section {
            ForEach(filters.indices, id: \.self) { index in
                let filter = filters[index]
                if !filter.options.isEmpty {
                    Picker(filter.title, selection: Binding(get: { option(index) },
                                                            set: { selections[index] = $0 })) {
                        ForEach(filter.options) { Text($0.title).tag($0.id) }
                    }.pickerStyle(.menu)
                }
            }
            HStack {
                if current.supportsLanguage {
                    Picker("语言", selection: $language) {
                        Text("不限").tag("")
                        Text("中文").tag("zh")
                        Text("英语").tag("en")
                        Text("日语").tag("ja")
                    }.pickerStyle(.menu)
                } else {
                    Text("已加载 \(listing.query == current ? listing.books.count : 0) 部")
                        .font(ReadingFont.metadata).foregroundStyle(.secondary)
                }
                Spacer()
                Button { load(current, reset: true) } label: {
                    Label("刷新", systemImage: "arrow.clockwise")
                }.labelStyle(.iconOnly).buttonStyle(.borderless).disabled(job.busy)
                    .accessibilityLabel("刷新" + source.name)
            }
            .onAppear { if listing.query != current { load(current) } }
            .onChange(of: current) { value in load(value) }

            if listing.query == current {
                ForEach(Array(listing.books.enumerated()), id: \.element.identity) { index, book in
                    if !settings.model.excludes(([book.title, book.subtitle] + book.tags).joined(separator: " ")) {
                        BrowseBookRow(book: book, revision: revision, rank: kind == .rank ? index + 1 : nil)
                    }
                }
                if let problem = job.problem {
                    BrowseProblem(key: source.key, problem: problem) { load(current) }
                } else if job.busy {
                    ProgressView("正在加载" + source.name)
                } else if listing.more {
                    Button("加载更多") { load(current) }
                        .accessibilityIdentifier("browse.more." + source.key)
                } else if listing.books.isEmpty {
                    Text("没有找到作品。").foregroundStyle(.secondary)
                }
            }
        } header: {
            Text(source.name)
        }
    }

    private func load(_ current: BrowseQuery, reset: Bool = false) {
        let pending = listing.begin(current, lane: lane, reset: reset)
        job.start({
            let page: BrowsePage = try await store.browse(pending.request, revision: revision)
            guard page.comics.allSatisfy({ $0.key == source.key }) else { throw SourceFailure("wrong_source") }
            return page
        }) { result in
            listing.accept(result, for: pending)
        }
    }
}

struct BrowseBookRow: View {
    let book: BrowseBook
    let revision: Int
    var rank: Int?
    @ObservedObject private var settings = PreferenceCenter.shared
    @ObservedObject private var saved = SavedStore.shared
    @ObservedObject private var history = BrowseHistory.shared

    var body: some View {
        if book.details {
            NavigationLink {
                BrowseDetailPage(identity: book.identity)
            } label: { row }
            .accessibilityIdentifier("browse.book." + book.key + "." + book.id)
        } else {
            row.accessibilityIdentifier("browse.title." + book.key + "." + book.id)
        }
    }

    private var row: some View {
        HStack(alignment: .center, spacing: Space.item) {
            if let rank {
                Text("\(rank)").font(ReadingFont.rank).foregroundStyle(.secondary)
                    .accessibilityLabel("第 \(rank) 名")
            }
            BrowsePicture(key: book.key, reference: book.cover, revision: revision)
                .id(book.cover)
                .frame(width: Metric.wideThumbnail, height: Metric.readingCover)
                .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Space.tight) {
                Text(book.title).font(ReadingFont.title)
                if settings.model.showFavorites && saved.value?.containing(book).isEmpty == false {
                    Label("已收藏", systemImage: "star.fill").font(ReadingFont.note)
                }
                if settings.model.showHistory && history.value.hasRead(book.identity) {
                    Label("已阅读", systemImage: "book").font(ReadingFont.note)
                }
                if !settings.model.compact && !book.subtitle.isEmpty { Text(book.subtitle).font(ReadingFont.metadata) }
                if !settings.model.compact && !book.tags.isEmpty {
                    Text(book.tags.prefix(4).joined(separator: " · "))
                        .font(ReadingFont.metadata).foregroundStyle(.secondary)
                }
            }
        }.accessibilityElement(children: .combine)
    }
}

struct BrowseTagResults: View {
    let key: String
    let tag: String
    let request: SourceRequest
    let scriptDigest: String?
    @ObservedObject private var store = SourceStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @State private var target: BrowseTagTarget?
    @State private var problem: SourceFailure?
    @State private var completed: Int?

    var body: some View {
        let revision = store.revision(key)
        List {
            if let source = store.state?.item(key), source.enabled && source.scriptDigest == scriptDigest {
                if completed == revision, let target {
                    BrowseCapabilities(source: source, kind: target.kind, channel: target.channel) { info, version in
                        BrowseFeed(source: source, revision: version, kind: target.kind,
                                   keyword: target.keyword, channel: target.channel,
                                   filters: target.kind == .category ? info.categoryFilters : info.filters,
                                   initialOptions: target.options)
                    }
                } else if completed == revision, let problem {
                    BrowseProblem(key: key, problem: problem) { completed = nil }
                } else {
                    ProgressView("正在读取" + source.name).task(id: revision) {
                        do {
                            let result: BrowseTagTarget = try await store.browse(request, revision: revision)
                            try Task.checkCancellation()
                            target = result
                            if result.kind == .search { history.value.remember(result.keyword) }
                        } catch {
                            guard !Task.isCancelled else { return }
                            target = nil
                            problem = error as? SourceFailure ?? SourceFailure("source_error")
                        }
                        completed = revision
                    }
                }
            } else {
                Text("这个漫画源已不可用。")
            }
        }
        .navigationTitle(tag)
    }
}
