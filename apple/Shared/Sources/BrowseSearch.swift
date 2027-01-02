import SwiftUI
import ReVeneraCore

struct BrowseSearch: View {
    @ObservedObject private var store = SourceStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @State private var selection: [String]?
    @State private var query: String
    @State private var submitted = ""
    @State private var managing = false
    @State private var searchingAll = false

    init(keyword: String) {
        _query = State(initialValue: keyword)
    }

    private var available: [ManagedSource] {
        store.state?.items.filter { $0.enabled && ($0.search || $0.direct == true) } ?? []
    }

    private var active: [ManagedSource] {
        let targets = history.value.active(in: available.map(\.key), defaultKey: store.state?.selected ?? "",
                                           selection: selection)
        return targets.compactMap { store.state?.item($0) }
    }

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        let selected = active
        let aggregate = selected.count > 1
        let localOnly = aggregate || history.value.privateReading
        let dictionary = selected.first { $0.search && $0.tagSuggestions == true }?.key
        let directOnly = sourceIsLink(text: term) || !selected.contains(where: \.search)
        let resolvers = selected.filter { $0.direct == true }
        List {
            if store.state == nil && !store.unavailable {
                ProgressView("正在打开漫画源")
            } else if available.isEmpty {
                Text("暂无支持搜索的漫画源。")
                Button("管理漫画源") { managing = true }
            } else {
                Section {
                    scope.onAppear {
                        if selection == nil { selection = active.map(\.key) }
                        if active.isEmpty { searchingAll = true }
                    }
                    if active.contains(where: { $0.builtin == "xkcd" }) {
                        Text("搜索 xkcd 可输入期号，例如 614。关键词仅匹配最新一期的标题与简介。")
                            .font(ReadingFont.metadata).foregroundStyle(.secondary)
                    }
                    HStack(spacing: Space.related) {
                        TextField("作品名、标签、编号或链接", text: $query)
                            #if os(iOS)
                            .textInputAutocapitalization(.never)
                            #endif
                            .submitLabel(.search)
                            .autocorrectionDisabled()
                            .onSubmit { submit(term) }
                            .accessibilityIdentifier("browse.query")
                        if !query.isEmpty {
                            Button { query = ""; submitted = "" } label: {
                                Label("清空搜索", systemImage: "xmark.circle.fill")
                            }.labelStyle(.iconOnly).buttonStyle(.borderless)
                        }
                        Button("搜索") { submit(term) }
                            .buttonStyle(.borderedProminent)
                            .disabled(term.isEmpty || selected.isEmpty)
                            .accessibilityIdentifier("browse.submit")
                    }
                }
                if selected.isEmpty {
                    Text("请选择可用的漫画源。")
                } else if !term.isEmpty && (directOnly || !resolvers.isEmpty) {
                    BrowseMatches(sources: resolvers, term: term, directOnly: directOnly, submitted: submitted == term)
                }
                if submitted.isEmpty { historyRows }
                if !directOnly && submitted.isEmpty {
                    // Never send an unsubmitted draft to multiple scripts or
                    // to a script while the reader has private mode enabled.
                    ForEach(selected.filter { $0.search && (!localOnly || term.isEmpty || $0.key == dictionary) }) { source in
                        BrowseCapabilities(source: source) { info, revision in
                            BrowseSuggestions(source: source, revision: revision, info: info, term: term,
                                              localOnly: localOnly, interactive: !aggregate) { tag in
                                if !aggregate || term.isEmpty { selection = [source.key] }
                                submit(tag)
                            }.id(localOnly)
                        }
                    }
                } else if !directOnly {
                    ForEach(selected.filter(\.search)) { source in
                        BrowseCapabilities(source: source) { info, revision in
                            BrowseFeed(source: source, revision: revision, kind: .search,
                                       keyword: submitted, filters: info.filters)
                        }
                    }
                }
            }
        }
        .onChange(of: query) { _ in if term != submitted { submitted = "" } }
        .sheet(isPresented: $managing) { SourceSheet(title: "漫画源") { SourceManager { EmptyView() } } }
    }

    private var scope: some View {
        DisclosureGroup(isExpanded: $searchingAll) {
            if available.count > 1 {
                Button("选择全部漫画源") { choose(available.map(\.key)) }
                    .accessibilityIdentifier("browse.all")
            }
            ForEach(available) { source in
                Toggle(source.name, isOn: Binding(get: { active.contains(source) }, set: { included in
                    let others = active.filter { $0.key != source.key }.map(\.key)
                    choose(included ? others + [source.key] : others)
                }))
                .accessibilityIdentifier("browse.target." + source.key)
            }
        } label: {
            Label(active.count == 1 ? (active.first?.name ?? "") : "已选 \(active.count) 个漫画源",
                  systemImage: "globe")
        }
    }

    @ViewBuilder private var historyRows: some View {
        if !history.value.searches.isEmpty && term.isEmpty {
            Section("搜索历史") {
                ForEach(history.value.searches, id: \.self) { item in
                    Button(item) { submit(item) }
                        .swipeActions {
                            Button("删除", role: .destructive) { history.value.forget(item) }
                        }
                        .contextMenu { Button("删除", role: .destructive) { history.value.forget(item) } }
                }
                Button("清空搜索历史", role: .destructive) { history.value.forget(nil) }
            }
        }
    }

    private func submit(_ value: String) {
        guard !value.isEmpty && !active.isEmpty else { return }
        if selection == nil { selection = active.map(\.key) }
        query = value
        submitted = value
        history.value.remember(value)
    }

    private func choose(_ keys: [String]) {
        selection = keys
        history.value.choose(keys)
    }
}

/// Links never enter suggestions or keyword search. A source change, account
/// switch or a new draft invalidates the previous matches before navigation.
private struct BrowseMatches: View {
    let sources: [ManagedSource]
    let term: String
    let directOnly, submitted: Bool
    @ObservedObject private var store = SourceStore.shared
    @State private var lane = UUID().uuidString
    @State private var completed: Query?
    @State private var matches = [BrowseIdentity]()
    @State private var failure: (String, SourceFailure)?
    @State private var retry = 0

    private struct Query: Equatable {
        let term: String
        let keys: [String]
        let revisions: [Int]
        let retry: Int
    }

    var body: some View {
        let query = Query(term: term, keys: sources.map(\.key),
                          revisions: sources.map { store.revision($0.key) }, retry: retry)
        Group {
            if query != completed {
                ProgressView().accessibilityLabel("正在识别作品")
            } else if !matches.isEmpty {
                ForEach(matches, id: \.self) { identity in
                    if let source = store.state?.item(identity.source) {
                        NavigationLink {
                            BrowseDetailPage(identity: identity)
                        } label: {
                            Label("打开漫画 · \(source.name)", systemImage: "book")
                        }
                        .accessibilityIdentifier("browse.direct." + identity.source)
                    }
                }
            } else if directOnly && submitted {
                if let (key, issue) = failure {
                    BrowseProblem(key: key, problem: issue) { retry += 1 }
                } else {
                    Text("所选漫画源无法识别这个编号或链接。")
                }
            }
        }
        .task(id: query) {
            guard query != completed else { return }
            do { try await Task.sleep(nanoseconds: 180_000_000) } catch { return }
            var found = [BrowseIdentity]()
            var issue: (String, SourceFailure)?
            for (key, revision) in zip(query.keys, query.revisions) {
                do {
                    let request = SourceRequest(op: "direct", key: key, keyword: term, lane: lane)
                    let match: BrowseDirect = try await store.browse(request, revision: revision)
                    if match.details, let id = match.id {
                        found.append(BrowseIdentity(source: key, comic: id))
                    }
                } catch let error as SourceFailure where error.code != "unsupported" {
                    issue = (key, error)
                } catch { }
                if Task.isCancelled { return }
            }
            matches = found
            failure = issue
            completed = query
        }
    }
}

private struct BrowseSuggestions: View {
    let source: ManagedSource
    let revision: Int
    let info: BrowseInfo
    let term: String
    let localOnly, interactive: Bool
    let choose: (String) -> Void
    @ObservedObject private var store = SourceStore.shared
    @State private var lane = UUID().uuidString
    @State private var suggestions = BrowseTags(tags: [])
    @State private var suggestedFor = ""
    @State private var resolving: String?

    private func label(_ keyword: String) -> String {
        let remote = suggestedFor == term ? suggestions.tagLabels?[keyword] : nil
        return remote ?? info.tagLabels?[keyword] ?? keyword
    }

    private var tags: [String] {
        var seen = Set<String>()
        let local = info.tags.filter { term.isEmpty || $0.localizedStandardContains(term) || label($0).localizedStandardContains(term) }
        let remote = suggestedFor == term ? suggestions.tags : []
        return Array((remote + local).filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(12))
    }

    var body: some View {
        if info.search && (!info.tags.isEmpty || info.suggest) {
            VStack(alignment: .leading, spacing: Space.related) {
                if !tags.isEmpty {
                    Text(source.name + " · 标签").font(ReadingFont.title)
                    ScrollView(.horizontal) {
                        HStack(spacing: Space.related) {
                            ForEach(tags, id: \.self) { tag in
                                Button(label(tag)) {
                                    if interactive && suggestedFor == term && suggestions.customTags?.contains(tag) == true {
                                        resolving = tag
                                    } else {
                                        choose(tag)
                                    }
                                }
                                    .buttonStyle(.bordered)
                                    .disabled(resolving != nil)
                                    .accessibilityIdentifier("browse.tag." + source.key + "." + tag)
                            }
                        }
                    }
                }
            }
            .onChange(of: term) { _ in resolving = nil }
            .task(id: resolving) {
                guard let tag = resolving else { return }
                var keyword = tag
                do {
                    let request = SourceRequest(op: "tagInput", key: source.key, keyword: tag, lane: lane)
                    let result: BrowseTagInput = try await store.browse(request, revision: revision)
                    keyword = result.keyword
                } catch let failure as SourceFailure where failure.code == "stale" {
                    if !Task.isCancelled { resolving = nil }
                    return
                } catch { } // The original suggestion is still a valid query.
                guard !Task.isCancelled, resolving == tag else { return }
                resolving = nil
                if store.revision(source.key) == revision { choose(keyword) }
            }
            .task(id: term) {
                guard info.suggest && !term.isEmpty else { return }
                do {
                    try await Task.sleep(nanoseconds: 220_000_000)
                    let request = SourceRequest(op: "suggest", key: source.key, keyword: term, lane: lane,
                                                localOnly: localOnly, interactive: interactive)
                    let reply: BrowseTags = try await store.browse(request, revision: revision)
                    guard !Task.isCancelled else { return }
                    suggestions = reply
                    suggestedFor = term
                } catch {
                    // Local tags and explicit searches remain available offline.
                }
            }
        }
    }
}
