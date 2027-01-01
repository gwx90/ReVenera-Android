import SwiftUI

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
        store.state?.items.filter { $0.enabled && $0.search } ?? []
    }

    private var active: [ManagedSource] {
        let targets = selection ?? history.value.active(in: available.map(\.key), defaultKey: store.state?.selected ?? "")
        return available.filter { targets.contains($0.key) }
    }

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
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
                        TextField("输入作品名或标签", text: $query)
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
                            .disabled(term.isEmpty || active.isEmpty)
                            .accessibilityIdentifier("browse.submit")
                    }
                }
                if active.isEmpty {
                    Text("请选择可用的漫画源。")
                } else if submitted.isEmpty {
                    historyRows
                    ForEach(active) { source in
                        BrowseCapabilities(source: source) { info, revision in
                            BrowseSuggestions(source: source, revision: revision, info: info, term: term) { tag in
                                selection = [source.key]
                                submit(tag)
                            }
                        }
                    }
                } else {
                    ForEach(active) { source in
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

private struct BrowseSuggestions: View {
    let source: ManagedSource
    let revision: Int
    let info: BrowseInfo
    let term: String
    let choose: (String) -> Void
    @ObservedObject private var store = SourceStore.shared
    @State private var lane = UUID().uuidString
    @State private var suggestions = [String]()
    @State private var suggestedFor = ""

    private var tags: [String] {
        var seen = Set<String>()
        let local = info.tags.filter { term.isEmpty || $0.localizedStandardContains(term) }
        let remote = suggestedFor == term ? suggestions : []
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
                                Button(tag) { choose(tag) }
                                    .buttonStyle(.bordered)
                                    .accessibilityIdentifier("browse.tag." + source.key + "." + tag)
                            }
                        }
                    }
                }
            }
            .task(id: term) {
                guard info.suggest && !term.isEmpty else { return }
                do {
                    try await Task.sleep(nanoseconds: 220_000_000)
                    let request = SourceRequest(op: "suggest", key: source.key, keyword: term, lane: lane)
                    let reply: BrowseTags = try await store.browse(request, revision: revision)
                    guard !Task.isCancelled else { return }
                    suggestions = reply.tags
                    suggestedFor = term
                } catch {
                    // Local tags and explicit searches remain available offline.
                }
            }
        }
    }
}
