import SwiftUI

/// When Discover already shows local books, keep the scroll position and
/// present the online ranking separately. Otherwise show it in the tab.
struct SourceRankingButton: View {
    @State private var showing = false

    var body: some View {
        Button { showing = true } label: {
            Label("漫画源排行榜", systemImage: "chart.bar")
        }
        .help("漫画源排行榜")
        .accessibilityIdentifier("source.ranking")
        .sheet(isPresented: $showing) {
            SourceSheet(title: "漫画源排行榜") { SourceDiscovery() }
        }
    }
}

struct SourceDiscovery: View {
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var managing = false
    @State private var login: ManagedSource?
    @State private var periods: [String: String] = [:]
    @State private var refresh = 0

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
                        Text("添加漫画源后，可以在这里查看排行榜。").foregroundStyle(.secondary)
                    }
                    Button { managing = true } label: {
                        Label("管理漫画源", systemImage: "slider.horizontal.3")
                    }
                    .accessibilityIdentifier("link.sources")
                    SourceActivity(job: job)
                }
                if let source = state.current {
                    ranking(source)
                    if source.enabled && source.ranking.isEmpty && source.search {
                        Section(source.builtin == "xkcd" ? "最新一期" : "作品预览") {
                            SourcePreviewRow(source: source)
                                .id(source.key)
                        }
                    }
                } else if !state.items.isEmpty {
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
        .sheet(item: $login) { source in
            SourceSheet(title: source.name) { SourceLogin(key: source.key) }
        }
    }

    @ViewBuilder private func ranking(_ source: ManagedSource) -> some View {
        let options = source.periods
        let period = options.first { $0.id == periods[source.key] } ?? options.first
        Section("排行榜 · " + source.name) {
            if let problem = source.rankingProblem {
                Text(problem.message)
                if problem.code == "denied" {
                    Button("允许排行榜使用此漫画源") {
                        job.change(SourceRequest(op: "grant", key: source.key, value: true))
                    }.disabled(job.busy).accessibilityIdentifier("source.allow")
                } else if problem.code == "disabled" {
                    Button("启用漫画源") {
                        job.change(SourceRequest(op: "enable", key: source.key, value: true))
                    }.disabled(job.busy)
                }
            } else if let period {
                if options.count > 1 {
                    Picker("周期", selection: Binding(get: { period.id }, set: { periods[source.key] = $0 })) {
                        ForEach(options) { Text($0.name).tag($0.id) }
                    }.pickerStyle(.menu)
                } else {
                    Text(period.name).font(ReadingFont.title)
                }
                RankingRows(source: source, period: period, refresh: refresh,
                            signIn: { login = source }, retry: { refresh += 1 })
            }
        }
    }
}

/// Fetch a sample only on request, keeping the absence of a ranking explicit.
private struct SourcePreviewRow: View {
    let source: ManagedSource
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var result: SourceComic?
    @State private var login = false

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            if let result {
                Text(result.title.isEmpty ? "暂无作品。" : result.title)
            }
            SourceActivity(job: job)
            if source.canLogin && !source.logged && (source.builtin == "komga" || job.problem?.needsLogin == true) {
                Button("登录并预览") { login = true }
                    .accessibilityIdentifier("source.signIn")
            } else {
                Button(result == nil ? "查看作品" : "刷新预览") { preview(source) }
                    .disabled(job.busy)
                    .accessibilityIdentifier("source.preview")
            }
        }
        .onChange(of: source) { _ in result = nil }
        .onDisappear(perform: job.stop)
        .sheet(isPresented: $login, onDismiss: {
            if let current = store.state?.current, current.key == source.key, current.logged {
                preview(current)
            }
        }) {
            SourceSheet(title: source.name) { SourceLogin(key: source.key) }
        }
    }

    private func preview(_ current: ManagedSource) {
        result = nil
        job.send(SourceRequest(op: "probe", key: current.key)) { (comic: SourceComic) in
            if store.state?.current == current { result = comic }
        }
    }
}

private struct RankingRows: View {
    let source: ManagedSource
    let period: RankingPeriod
    let refresh: Int
    let signIn, retry: () -> Void
    @ObservedObject private var store = SourceStore.shared
    @State private var completed: Query?
    @State private var results = [SourceComic]()
    @State private var problem: SourceFailure?

    private struct Query: Equatable {
        let source: ManagedSource
        let period: RankingPeriod
        let refresh: Int
    }

    var body: some View {
        let query = Query(source: source, period: period, refresh: refresh)
        VStack(alignment: .leading, spacing: Space.item) {
            if store.expired.contains(source.key) {
                failure(SourceFailure("login_expired"))
            } else if completed != query {
                ProgressView("正在加载排行榜")
            } else if let problem {
                failure(problem)
            } else {
                if results.isEmpty { Text("本期暂无作品。") }
                ForEach(Array(results.enumerated()), id: \.offset) { index, comic in
                    HStack(alignment: .firstTextBaseline, spacing: Space.item) {
                        Text("\(index + 1)").font(ReadingFont.rank).foregroundStyle(.secondary)
                        Text(comic.title)
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("第 \(index + 1) 名，\(comic.title)")
                }
                Button("刷新排行榜", action: retry)
            }
        }
        .task(id: query) {
            guard !store.expired.contains(source.key) else { return }
            do {
                let response = try await store.ranking(source, period: period.id)
                guard !Task.isCancelled, store.state?.current == source else { return }
                problem = nil
                results = response.comics
            } catch {
                guard !Task.isCancelled, store.state?.current == source else { return }
                problem = error as? SourceFailure ?? SourceFailure("source_error")
                results = []
            }
            completed = query
        }
    }

    @ViewBuilder private func failure(_ issue: SourceFailure) -> some View {
        Text(issue.message).accessibilityIdentifier("source.problem")
        if issue.needsLogin && source.canLogin {
            Button("登录漫画源", action: signIn).accessibilityIdentifier("source.signIn")
        } else {
            Button("重试", action: retry)
        }
    }
}
