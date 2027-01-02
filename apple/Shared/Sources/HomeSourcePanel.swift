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
                dailyOptions(choices)
            }
            approval(source)
            let note: LocalizedStringKey = ranking ?
                "变更漫画源、脚本或周期后需重新授权。漫画源的排行权限由源管理单独控制。" :
                "排除已读、已下载和屏蔽的作品。更换漫画源、频道、标签或脚本后需重新授权。"
            Text(note).font(.footnote).foregroundStyle(.secondary)
        } else if slot.sourceKey != nil {
            Button("清除不可用的来源和授权") { slot.chooseSource(nil, period: nil) }
        } else if choices.isEmpty {
            let note: LocalizedStringKey = ranking ? "请先启用提供排行的漫画源。" : "请先启用提供发现频道、分类或搜索的漫画源。"
            Text(note).foregroundStyle(.secondary)
        }
    }

    private func approval(_ source: ManagedSource) -> some View {
        let selection = HomeSourceSelection(slot: slot, state: store.state)
        let label: LocalizedStringKey = slot.additionalSources.isEmpty ?
            "允许这份模块使用\(source.name)" : "允许这份模块使用所选的 \(slot.sourceKeys.count) 个漫画源"
        return Toggle(label, isOn: Binding(get: {
            selection?.approved(by: slot) == true
        }, set: { allowed in
            if allowed, let selection, selection == HomeSourceSelection(slot: slot, state: store.state) {
                selection.approve(&slot)
            } else {
                slot.approveScript(nil)
            }
        }))
        .disabled(selection == nil || (slot.kind == .sourceRanking && source.periods.allSatisfy { $0.id != slot.period }))
    }

    @ViewBuilder private func dailyOptions(_ sources: [ManagedSource]) -> some View {
        let options = sources.filter { $0.key != slot.sourceKey }
        let missing = slot.additionalSources.filter { key in !options.contains { $0.key == key } }
        if !options.isEmpty {
            DisclosureGroup("附加漫画源（已选 \(slot.additionalSources.count) 个）") {
                ForEach(options) { item in
                    Toggle(item.name, isOn: Binding(get: {
                        slot.additionalSources.contains(item.key)
                    }, set: { slot.includeSource(item.key, enabled: $0) }))
                    .disabled(!slot.additionalSources.contains(item.key) && slot.sourceKeys.count >= LocalModule.maxSources)
                }
                Text("最多选择 64 个漫画源。不填标签时，附加漫画源使用各自的首个发现频道。")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        ForEach(missing, id: \.self) { key in
            Button("移除不可用的漫画源 \(key)") { slot.includeSource(key, enabled: false) }
        }
        TextField("推荐标签（可选）", text: $slot.tagInput, axis: .vertical)
            .lineLimit(1...4)
        if !slot.validTags {
            Label("最多 32 个标签，每个标签不得超过 4096 字节。", systemImage: "exclamationmark.triangle")
                .font(.footnote)
        }
        Text("多个标签用逗号分隔。填写后按分类推荐，没有匹配的分类时会将标签发送给所选漫画源进行搜索。")
            .font(.footnote).foregroundStyle(.secondary)
        if slot.tags.isEmpty { channelPicker() }
    }

    @ViewBuilder private func channelPicker() -> some View {
        let channels = store.homeMenus.choices(slot, in: current(), state: store.state, revisions: store.revisions)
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
            if !slot.tags.isEmpty { return slot.tags.prefix(2).joined(separator: "、") }
            guard let channel = slot.channel else { return nil }
            return store.homeMenus.choices(slot, in: current(), state: store.state, revisions: store.revisions)
                .first { $0.id == channel }?.title
        }
        VStack(alignment: .leading, spacing: Space.item) {
            let detail = [slot.additionalSources.isEmpty ? source?.name : nil, section]
                .compactMap { $0 }.joined(separator: " · ")
            (detail.isEmpty ? slot.heading : Text("\(slot.heading) · \(detail)"))
                .font(ReadingFont.heading).lineLimit(2).accessibilityAddTraits(.isHeader)
            if let source, let feed = HomeSourceFeed(slot: slot, state: store.state, revisions: store.revisions, day: day),
               current().permits("read", for: slot), !editing() {
                content(source, feed: feed)
            } else if !editing() {
                Button(action: edit) { Label("选择漫画源并授权", systemImage: "lock") }
                    .accessibilityIdentifier("module.configure." + slot.id)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in
            day = LocalModule.day(Date())
        }
        .task(id: phase) { if phase == .active { day = LocalModule.day(Date()) } }
    }

    @ViewBuilder private func content(_ source: ManagedSource, feed: HomeSourceFeed) -> some View {
        if slot.kind == .sourceRanking && !source.periods.contains(where: { $0.id == slot.period }) {
            Button("重新选择排行周期", action: edit)
        } else if slot.additionalSources.isEmpty && store.expired.contains(source.key) {
            BrowseProblem(key: source.key, problem: SourceFailure("login_expired"), retry: edit)
        } else if slot.kind == .sourceRanking && !source.granted {
            Button("允许排行榜使用\(source.name)") {
                guard current().permits("query-ranking", for: slot, editing: editing()),
                      store.state?.item(source.key) == source else { return }
                job.change(SourceRequest(op: "grant", key: source.key, scriptDigest: source.scriptDigest, value: true))
            }.disabled(job.busy)
            SourceActivity(job: job)
        } else {
            if !slot.additionalSources.isEmpty, let expired = slot.sourceKeys.first(where: { store.expired.contains($0) }) {
                BrowseProblem(key: expired, problem: SourceFailure("login_expired"), retry: edit)
            }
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
    @State private var mixedBooks: [BrowseBook]?
    @State private var requestedBatch: Int32 = 0
    // Publish new exclusions with the successful response only. Failed
    // requests and retries leave the last good batch on screen.
    @State private var requestedPrevious = [BrowseIdentity]()
    @State private var previous = [BrowseIdentity]()
    @State private var manageSources = false
    @State private var batch: Int32 = 0
    @State private var loading = false
    @State private var issue: SourceFailure?
    @State private var destination: HomeSourceFeed.Row?
    @State private var request = UUID()
    @State private var completed: UUID?
    @State private var append = false

    private var ranking: Bool { feed.slot.kind == .sourceRanking }

    private func permits(_ action: String) -> Bool {
        feed.permits(action, layout: current(), editing: editing(), state: store.state,
                     revisions: store.revisions, day: LocalModule.day(Date()))
    }

    // Another window may have learned that the current channel disappeared.
    private var channelAvailable: Bool {
        guard !ranking, let query = listing.query else { return true }
        let channels = store.homeMenus.choices(feed.slot, in: current(), state: store.state, revisions: store.revisions)
        return (try? feed.query(discover: channels)) == query
    }

    private var result: HomeSourceFeed.Result {
        guard channelAvailable else { return HomeSourceFeed.Result(rows: [], more: false) }
        return feed.select(mixedBooks ?? listing.books, blocked: settings.model.blocked, progress: history.value,
                           downloads: saved.value?.downloads ?? [], batch: batch, previous: previous)
    }

    var body: some View {
        let items = result
        VStack(alignment: .leading, spacing: Space.item) {
            if !items.rows.isEmpty {
                ModuleBooks(style: feed.slot.style, books: items.rows) { card($0) }
            }
            if let issue {
                if issue.code == "missing_channel" || issue.code == "no_discovery" || issue.code == "unsupported" {
                    Text(issue.message).foregroundStyle(.secondary)
                    Button("修改来源", action: edit)
                } else if issue.needsLogin && !feed.slot.additionalSources.isEmpty {
                    Text(issue.message).foregroundStyle(.secondary)
                    Button("管理漫画源") { manageSources = true }
                } else {
                    BrowseProblem(key: key, problem: issue) {
                        retry(appending: append, target: requestedBatch, seen: requestedPrevious)
                    }
                }
            } else if loading {
                ProgressView("正在加载")
            } else if !channelAvailable {
                Text(SourceFailure("missing_channel").message).foregroundStyle(.secondary)
                Button("修改来源", action: edit)
            } else if (listing.page > 0 || mixedBooks != nil) && items.rows.isEmpty {
                Text("暂无符合条件的作品。").foregroundStyle(.secondary)
            }
            HStack {
                if items.more || mixedBooks != nil {
                    Button(LocalizedStringKey(ranking ? "显示更多" : "换一批")) {
                        guard permits("refresh") else { return }
                        let next: Int32 = batch == .max ? 0 : batch + 1
                        let seen = ranking ? [] : items.rows.map(\.id)
                        if feed.slot.mixed {
                            retry(appending: false, target: next, seen: seen)
                        } else {
                            previous = seen
                            batch = next
                        }
                    }
                }
                if channelAvailable && listing.more && (!ranking || !items.more) {
                    Button("加载更多") {
                        retry(appending: true, seen: ranking ? [] : items.rows.map(\.id))
                    }
                }
                Spacer()
                Button { retry(appending: false) } label: {
                    Label("刷新", systemImage: "arrow.clockwise")
                        #if os(iOS)
                        .frame(minWidth: Metric.target, minHeight: Metric.target).contentShape(Rectangle())
                        #endif
                }.labelStyle(.iconOnly).accessibilityLabel(Text("刷新\(feed.slot.heading)"))
            }
            .disabled(loading)
        }
        .task(id: request) { await load() }
        .sheet(isPresented: $manageSources) {
            SourceSheet(title: "管理漫画源") { SourceManager { EmptyView() } }
        }
        .sheet(item: $destination) { row in
            SourceSheet(title: "作品详情") { BrowseDetailPage(identity: row.book.identity) }
        }
    }

    private func card(_ row: HomeSourceFeed.Row) -> some View {
        let list = feed.slot.style == .list
        return Button {
            guard permits("open-details"), let live = result.rows.first(where: { $0.id == row.id }),
                  live.book.details else { return }
            destination = live
        } label: {
            let layout = list ? AnyLayout(HStackLayout(spacing: Space.item)) :
                AnyLayout(VStackLayout(alignment: .leading, spacing: Space.related))
            layout {
                if let rank = row.rank {
                    Text("\(rank)").font(ReadingFont.rank).accessibilityLabel(Text("第 \(rank) 名"))
                }
                BrowsePicture(key: row.book.key, reference: row.book.cover, revision: feed.revision(for: row.book.key))
                    .aspectRatio(Metric.coverRatio, contentMode: .fit)
                    .frame(width: list ? Metric.thumbnail : nil,
                           height: list ? Metric.thumbnail / Metric.coverRatio : nil)
                    .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: Space.tight) {
                    Text(row.book.title).font(ReadingFont.title).lineLimit(2)
                    if !feed.slot.additionalSources.isEmpty, let source = store.state?.item(row.book.key) {
                        Text(source.name).font(ReadingFont.note).foregroundStyle(.secondary)
                    }
                }
                if list { Spacer() }
            }
            .padding(list ? Space.item : 0).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!row.book.details)
        .accessibilityIdentifier("module.book." + feed.slot.id + "." +
            (feed.slot.additionalSources.isEmpty ? "" : row.book.key + ".") + row.book.id)
    }

    private func retry(appending: Bool, target: Int32 = 0, seen: [BrowseIdentity] = []) {
        guard permits("refresh"), !appending || channelAvailable else { return }
        requestedBatch = target
        requestedPrevious = seen
        append = appending
        request = UUID()
    }

    @MainActor private func loadMixed(_ generation: UUID) async throws {
        let selected = try feed.daily(lane: lane, batch: requestedBatch, language: settings.model.filterLanguage)
        // Keep the primary channel picker available for a mixed shelf. Tag
        // mode needs no Discover metadata. A partial failure is left to Rust.
        if selected.tags.isEmpty && mixedBooks == nil {
            let metadata = SourceRequest(op: "browseInfo", key: key, kind: "discover", lane: lane)
            let info: BrowseInfo? = try? await store.browse(metadata, revision: feed.revision)
            guard generation == request, permits("read"), !Task.isCancelled else { return }
            if let info { store.homeMenus.remember(info.discover, for: feed, in: current()) }
        }
        let page = try await store.homeDaily(selected)
        guard generation == request, permits("read"), !Task.isCancelled else { return }
        mixedBooks = page.comics
        previous = requestedPrevious
        batch = selected.batch
        completed = generation
    }

    @MainActor private func load() async {
        let action = ranking ? "query-ranking" : "read"
        guard completed != request, permits(action) else { return }
        loading = true
        issue = nil
        let generation = request
        defer { if generation == request { loading = false } }
        do {
            if feed.slot.mixed {
                try await loadMixed(generation)
                return
            }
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
            previous = requestedPrevious
            listing = pending
            completed = generation
        } catch {
            guard generation == request, permits(action), !Task.isCancelled else { return }
            issue = error as? SourceFailure ?? SourceFailure("source_error")
            if issue?.code == "missing_channel" || issue?.code == "stale" { mixedBooks = nil }
        }
    }
}
