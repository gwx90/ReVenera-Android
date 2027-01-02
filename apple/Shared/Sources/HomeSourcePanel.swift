import SwiftUI

/// Choosing a source edits the private draft only. No queries or global
/// permission changes are made before the user saves the layout.
struct HomeSourceSettings: View {
    @Binding var slot: LocalModule
    let current: () -> LocalLayout
    @ObservedObject private var store = SourceStore.shared

    var body: some View {
        let ranking = slot.kind == .sourceRanking
        let choices = (store.state?.items ?? []).filter { $0.enabled && (!ranking || !$0.periods.isEmpty) }
        let source = choices.first { $0.key == slot.sourceKey }
        Picker("漫画源", selection: Binding(get: { source?.key ?? "" }, set: { key in
            let item = choices.first { $0.key == key }
            slot.chooseSource(item?.key, period: ranking ? item?.periods.first?.id : nil)
        })) {
            Text("请选择").tag("")
            ForEach(choices) { Text($0.name).tag($0.key) }
        }
        if let source {
            if ranking {
                Picker("周期", selection: Binding(get: { slot.period ?? "" }, set: {
                    slot.chooseSource(source.key, period: $0)
                })) {
                    if !source.periods.contains(where: { $0.id == slot.period }) {
                        Text("请选择").tag("")
                    }
                    ForEach(source.periods) { Text($0.name).tag($0.id) }
                }
            } else {
                channelPicker(source)
            }
            Toggle("允许这份模块使用\(source.name)", isOn: Binding(get: {
                slot.approves(source.scriptDigest)
            }, set: { slot.approveScript($0 ? source.scriptDigest : nil) }))
                .disabled(source.scriptDigest == nil || (ranking && source.periods.allSatisfy { $0.id != slot.period }))
            let note: LocalizedStringKey = ranking ?
                "变更漫画源、脚本或周期后需重新授权。漫画源的排行权限由源管理单独控制。" :
                "排除已读、已下载和屏蔽的作品。更换漫画源、频道或脚本后需重新授权。"
            Text(note).font(.footnote).foregroundStyle(.secondary)
        } else if slot.sourceKey != nil {
            Button("清除不可用的来源和授权") { slot.chooseSource(nil, period: nil) }
        } else if choices.isEmpty {
            let note: LocalizedStringKey = ranking ? "请先启用提供排行的漫画源。" : "请先启用提供发现频道的漫画源。"
            Text(note).foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private func channelPicker(_ source: ManagedSource) -> some View {
        let channels = store.homeMenus.choices(slot, in: current(), source: source, revision: store.revision(source.key))
        if !channels.isEmpty || slot.channel != nil {
            Picker("发现频道", selection: Binding(get: { slot.channel }, set: { slot.chooseChannel($0) })) {
                Text("默认（首个频道）").tag(String?.none)
                if let selected = slot.channel, !channels.contains(where: { $0.id == selected }) {
                    Text(selected).tag(Optional(selected))
                }
                ForEach(channels) { Text($0.title).tag(Optional($0.id)) }
            }
            .pickerStyle(.menu)
        }
        if channels.isEmpty {
            Text("默认使用首个频道。保存授权并在首页加载后，可在这里选择发现频道。")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct HomeSourcePanel: View {
    let slot: LocalModule
    let edit: () -> Void
    let current: () -> LocalLayout
    let editing: () -> Bool
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var day = LocalModule.day(Date())
    @Environment(\.scenePhase) private var phase

    var body: some View {
        let source = slot.sourceKey.flatMap { store.state?.item($0) }
        let section = source.flatMap { item -> String? in
            if let period = slot.period { return item.periods.first { $0.id == period }?.name }
            guard let channel = slot.channel else { return nil }
            return store.homeMenus.choices(slot, in: current(), source: item, revision: store.revision(item.key))
                .first { $0.id == channel }?.title
        }
        VStack(alignment: .leading, spacing: Space.item) {
            Text([slot.heading, source?.name, section]
                .compactMap { $0 }.joined(separator: " · "))
                .font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
            if let source, source.enabled, slot.approves(source.scriptDigest),
               current().permits("read", for: slot), !editing() {
                content(source)
            } else if !editing() {
                Button(action: edit) { Label("选择漫画源并授权", systemImage: "lock") }
                    .accessibilityIdentifier("module.configure." + slot.id)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in
            day = LocalModule.day(Date())
        }
        .onChange(of: phase) { if $0 == .active { day = LocalModule.day(Date()) } }
    }

    @ViewBuilder private func content(_ source: ManagedSource) -> some View {
        if slot.kind == .sourceRanking && !source.periods.contains(where: { $0.id == slot.period }) {
            Button("重新选择排行周期", action: edit)
        } else if store.expired.contains(source.key) {
            BrowseProblem(key: source.key, problem: SourceFailure("login_expired"), retry: edit)
        } else if slot.kind == .sourceRanking && !source.granted {
            Button("允许排行榜使用\(source.name)") {
                guard current().permits("query-ranking", for: slot, editing: editing()),
                      store.state?.item(source.key) == source else { return }
                job.change(SourceRequest(op: "grant", key: source.key, value: true))
            }.disabled(job.busy)
            SourceActivity(job: job)
        } else {
            let feed = HomeSourceFeed(slot: slot, revision: store.revision(source.key), day: day)
            HomeSourceCards(feed: feed, key: source.key, current: current, editing: editing, edit: edit)
                .id(feed)
        }
    }
}

private struct HomeSourceCards: View {
    let feed: HomeSourceFeed
    let key: String
    let current: () -> LocalLayout
    let editing: () -> Bool
    let edit: () -> Void
    @ObservedObject private var store = SourceStore.shared
    @ObservedObject private var saved = SavedStore.shared
    @ObservedObject private var history = BrowseHistory.shared
    @ObservedObject private var settings = PreferenceCenter.shared
    @State private var lane = UUID().uuidString
    @State private var listing = BrowseListing()
    @State private var batch: Int32 = 0
    @State private var loading = false
    @State private var issue: SourceFailure?
    @State private var destination: HomeSourceFeed.Row?
    @State private var request = UUID()
    @State private var completed: UUID?
    @State private var append = false

    private var ranking: Bool { feed.slot.kind == .sourceRanking }

    private func permits(_ action: String) -> Bool {
        feed.permits(action, layout: current(), editing: editing(), source: store.state?.item(key),
                     revision: store.revision(key), day: LocalModule.day(Date()))
    }

    // Another window may have learned that the current channel disappeared.
    private var channelAvailable: Bool {
        guard !ranking, let query = listing.query else { return true }
        guard let source = store.state?.item(key) else { return false }
        let channels = store.homeMenus.choices(feed.slot, in: current(), source: source, revision: store.revision(key))
        return (try? feed.query(discover: channels)) == query
    }

    private var result: HomeSourceFeed.Result {
        guard channelAvailable else { return HomeSourceFeed.Result(rows: [], more: false) }
        return feed.select(listing.books, blocked: settings.model.blocked, progress: history.value,
                    downloads: saved.value?.downloads ?? [], batch: batch)
    }

    var body: some View {
        let items = result
        VStack(alignment: .leading, spacing: Space.item) {
            if !items.rows.isEmpty {
                ModuleBooks(style: feed.slot.style, books: items.rows) { card($0) }
            }
            if let issue {
                if issue.code == "missing_channel" || issue.code == "no_discovery" {
                    Text(issue.message).foregroundStyle(.secondary)
                    Button("修改来源", action: edit)
                } else {
                    BrowseProblem(key: key, problem: issue) { retry(appending: append) }
                }
            } else if loading {
                ProgressView("正在加载")
            } else if !channelAvailable {
                Text(SourceFailure("missing_channel").message).foregroundStyle(.secondary)
                Button("修改来源", action: edit)
            } else if listing.page > 0 && items.rows.isEmpty {
                Text("暂无符合条件的作品。").foregroundStyle(.secondary)
            }
            HStack {
                if items.more {
                    Button(LocalizedStringKey(ranking ? "显示更多" : "换一批")) {
                        guard permits("refresh") else { return }
                        batch = batch == .max ? 0 : batch + 1
                    }
                }
                if channelAvailable && listing.more && (!ranking || !items.more) {
                    Button("加载更多") { retry(appending: true) }
                }
                Spacer()
                Button { retry(appending: false) } label: {
                    Label("刷新", systemImage: "arrow.clockwise")
                        .frame(minWidth: Metric.target, minHeight: Metric.target).contentShape(Rectangle())
                }.labelStyle(.iconOnly).accessibilityLabel(Text("刷新\(feed.slot.heading)"))
            }
            .disabled(loading)
        }
        .task(id: request) { await load() }
        .sheet(item: $destination) { row in
            SourceSheet(title: "作品详情") { BrowseDetailPage(identity: row.book.identity) }
        }
    }

    private func card(_ row: HomeSourceFeed.Row) -> some View {
        let list = feed.slot.style == .list
        return Button {
            guard permits("open-details"), row.book.details, result.rows.contains(where: { $0.id == row.id }) else { return }
            destination = row
        } label: {
            let layout = list ? AnyLayout(HStackLayout(spacing: Space.item)) :
                AnyLayout(VStackLayout(alignment: .leading, spacing: Space.related))
            layout {
                if let rank = row.rank {
                    Text("\(rank)").font(ReadingFont.rank).accessibilityLabel(Text("第 \(rank) 名"))
                }
                BrowsePicture(key: key, reference: row.book.cover, revision: feed.revision)
                    .aspectRatio(Metric.coverRatio, contentMode: .fit)
                    .frame(width: list ? Metric.thumbnail : nil)
                    .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
                    .accessibilityHidden(true)
                Text(row.book.title).font(ReadingFont.title).lineLimit(2)
                if list { Spacer() }
            }
            .padding(list ? Space.item : 0).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!row.book.details)
        .accessibilityIdentifier("module.book." + feed.slot.id + "." + row.book.id)
    }

    private func retry(appending: Bool) {
        guard permits("refresh"), !appending || channelAvailable else { return }
        append = appending
        request = UUID()
    }

    @MainActor private func load() async {
        let action = ranking ? "query-ranking" : "read"
        guard completed != request, permits(action) else { return }
        loading = true
        issue = nil
        let generation = request
        defer { if generation == request { loading = false } }
        do {
            let query: BrowseQuery
            if append, let previous = listing.query {
                guard channelAvailable else { return }
                query = previous
            } else if ranking {
                query = try feed.query()
            } else {
                let metadata = SourceRequest(op: "browseInfo", key: key, kind: "discover", lane: lane)
                let info: BrowseInfo = try await store.browse(metadata, revision: feed.revision)
                guard generation == request, permits(action), !Task.isCancelled else { return }
                store.homeMenus.remember(info.discover, for: feed, in: current())
                query = try feed.query(discover: info.discover)
            }
            guard generation == request, permits(action), !Task.isCancelled else { return }
            // Failed requests never advance a cursor or discard the last good page.
            var pending = listing
            let load = pending.begin(query, lane: lane, reset: !append)
            let response: BrowsePage = try await store.browse(load.request, revision: feed.revision)
            guard generation == request, permits(action), !Task.isCancelled else { return }
            guard pending.accept(response, for: load) else { throw SourceFailure("wrong_source") }
            if !append { batch = 0 }
            else if !ranking { batch = batch == .max ? 0 : batch + 1 }
            listing = pending
            completed = generation
        } catch {
            guard generation == request, permits(action), !Task.isCancelled else { return }
            issue = error as? SourceFailure ?? SourceFailure("source_error")
        }
    }
}
