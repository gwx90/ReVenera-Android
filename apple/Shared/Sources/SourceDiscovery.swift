import SwiftUI

/// Preserve local books, their search text and scroll position when opening
/// a remote source. The browser owns the navigation stack inside its sheet.
struct BrowseButton: View {
    enum Destination: String {
        case discover = "在线发现与排行"
        case categories = "在线分类"
        case search = "在线搜索"

        var symbol: String {
            switch self {
            case .discover: return "safari"
            case .categories: return "square.grid.2x2"
            case .search: return "magnifyingglass.circle"
            }
        }
    }

    let destination: Destination
    var keyword = ""
    @State private var showing = false

    var body: some View {
        Button { showing = true } label: {
            Label(destination.rawValue, systemImage: destination.symbol)
        }
        .help(destination.rawValue)
        .accessibilityIdentifier(destination == .search ? "browse.search" :
                                    destination == .categories ? "browse.categories" : "source.ranking")
        .sheet(isPresented: $showing) {
            SourceSheet(title: destination.rawValue) {
                switch destination {
                case .search: BrowseSearch(keyword: keyword)
                case .categories: SourceDiscovery(categories: true)
                case .discover: SourceDiscovery()
                }
            }
        }
    }
}

struct SourceDiscovery: View {
    var categories = false
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var managing = false
    @State private var displayedKey: String?

    var body: some View {
        List {
            if let state = store.state {
                Section {
                    if !state.items.isEmpty {
                        Picker("漫画源", selection: Binding(get: { state.selected }, set: { value in
                            job.change(SourceRequest(op: "select", key: value))
                        })) {
                            if state.current == nil { Text("请选择").tag("") }
                            ForEach(state.items) { item in
                                Text(item.enabled ? item.name : item.name + " · 已停用")
                                    .tag(item.key).disabled(!item.enabled)
                            }
                        }
                        .pickerStyle(.menu)
                        .disabled(job.busy)
                    } else {
                        Label("暂无漫画源", systemImage: "globe").font(ReadingFont.title)
                        Text("添加漫画源后，可以在这里浏览作品。").foregroundStyle(.secondary)
                    }
                    Button { managing = true } label: {
                        Label("管理漫画源", systemImage: "slider.horizontal.3")
                    }
                    .accessibilityIdentifier("link.sources")
                    SourceActivity(job: job)
                }
                if let source = state.current, !managing || displayedKey == source.key {
                    SourceChannels(source: source, categories: categories)
                        .id(source.key)
                        .onAppear { displayedKey = source.key }
                } else if !state.items.isEmpty && !managing {
                    Text("请在漫画源管理中启用并选择漫画源。")
                }
            } else if store.unavailable {
                Text(SourceFailure("storage").message)
                Button("重试", action: store.open)
            } else {
                ProgressView("正在打开漫画源")
            }
        }
        .onDisappear(perform: job.stop)
        .sheet(isPresented: $managing) {
            SourceSheet(title: "漫画源") { SourceManager { EmptyView() } }
        }
    }
}

private struct SourceChannels: View {
    let source: ManagedSource
    let categories: Bool
    @StateObject private var job = SourceJob()
    @State private var selected: String?
    @State private var period: String?
    @State private var ranking = false

    var body: some View {
        BrowseCapabilities(source: source, kind: categories ? .category : .discover) { info, revision in
            if categories {
                channels(info.categories, revision: revision)
            } else {
                let periods = info.periods(for: source)
                if !info.discover.isEmpty && !periods.isEmpty {
                    Picker("内容", selection: $ranking) {
                        Text("发现").tag(false)
                        Text("排行榜").tag(true)
                    }.pickerStyle(.segmented)
                }
                if !periods.isEmpty && (ranking || info.discover.isEmpty) {
                    rankingSection(periods, revision: revision)
                } else if !info.discover.isEmpty {
                    if periods.isEmpty {
                        Text("这个漫画源没有排行榜。").font(ReadingFont.metadata).foregroundStyle(.secondary)
                    }
                    channels(info.discover, revision: revision)
                } else {
                    Text("这个漫画源没有发现频道或排行榜。").foregroundStyle(.secondary)
                    if info.search || source.direct == true { BrowseButton(destination: .search) }
                }
            }
        }
    }

    @ViewBuilder private func channels(_ items: [BrowseChoice], revision: Int) -> some View {
        if let current = items.first(where: { $0.id == selected }) ?? items.first {
            if items.count > 1 {
                Picker(categories ? "分类" : "频道", selection: Binding(get: { current.id }, set: { selected = $0 })) {
                    ForEach(items) { Text($0.title).tag($0.id) }
                }.pickerStyle(.menu)
            } else {
                Text(current.title).font(ReadingFont.title)
            }
            if categories {
                BrowseCapabilities(source: source, kind: .category, channel: current.id) { info, revision in
                    BrowseFeed(source: source, revision: revision, kind: .category,
                               channel: current.id, filters: info.categoryFilters)
                }.id(current.id)
            } else {
                BrowseFeed(source: source, revision: revision, kind: .discover, channel: current.id)
            }
        } else {
            Text("这个漫画源没有可用分类。").foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private func rankingSection(_ periods: [BrowseChoice], revision: Int) -> some View {
        if let problem = source.rankingProblem {
            Text(problem.message)
            if problem.code == "denied" {
                Button("允许排行榜使用此漫画源") {
                    job.change(SourceRequest(op: "grant", key: source.key, scriptDigest: source.scriptDigest, value: true))
                }.disabled(job.busy).accessibilityIdentifier("source.allow")
                SourceActivity(job: job)
            }
        } else if let current = periods.first(where: { $0.id == period }) ?? periods.first {
            if periods.count > 1 {
                Picker("周期", selection: Binding(get: { current.id }, set: { period = $0 })) {
                    ForEach(periods) { Text($0.title).tag($0.id) }
                }.pickerStyle(.menu)
            } else {
                Text(current.title).font(ReadingFont.title)
            }
            BrowseFeed(source: source, revision: revision, kind: .rank, channel: current.id)
        }
    }
}
