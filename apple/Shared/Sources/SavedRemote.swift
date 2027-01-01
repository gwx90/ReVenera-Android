import SwiftUI

struct RemoteMembership: View {
    let book: BrowseBook
    @ObservedObject private var sources = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var info: RemoteFolders?

    var body: some View {
        let revision = sources.revision(book.key)
        List {
            if let info {
                Section(book.title) {
                    ForEach(info.folders.filter { $0.id != info.allId }) { folder in
                        Toggle(folder.title, isOn: Binding(get: { folder.selected }, set: { selected in
                            change(folder.id, selected: selected, revision: revision)
                        }))
                        .disabled(job.busy || !info.canModify)
                    }
                    if !info.canModify { Text("此漫画源只支持查看网络收藏。").foregroundStyle(.secondary) }
                }
            }
            if let error = job.problem {
                BrowseProblem(key: book.key, problem: error) { reload(revision) }
            } else if job.busy { ProgressView("正在同步收藏") }
        }
        .navigationTitle("网络收藏")
        .onAppear { reload(revision) }
        .onChange(of: revision) { new in info = nil; reload(new) }
        .onDisappear(perform: job.stop)
    }

    private func reload(_ revision: Int) {
        let request = SourceRequest(op: "remoteFolders", key: book.key, id: book.id)
        job.start({ try await sources.browse(request, revision: revision) }) { (result: RemoteFolders) in
            info = result
        }
    }

    private func change(_ folder: String, selected: Bool, revision: Int) {
        let request = SourceRequest(op: "remoteFavorite", key: book.key, id: book.id, folder: folder,
                                    enabled: selected, favoriteId: book.favoriteId)
        job.start({ try await sources.browse(request, revision: revision) }) { (_: RemoteSaved) in reload(revision) }
    }
}

struct SavedRemote: View {
    @ObservedObject private var sources = SourceStore.shared
    @State private var key: String?
    var body: some View {
        let enabled = sources.state?.items.filter(\.enabled) ?? []
        let selected = key ?? sources.state?.current?.key ?? enabled.first?.key ?? ""
        List {
            if !enabled.isEmpty {
                Picker("漫画源", selection: Binding(get: { selected }, set: { key = $0 })) {
                    ForEach(enabled) { Text($0.name).tag($0.key) }
                }.pickerStyle(.menu)
            }
            if let source = enabled.first(where: { $0.key == selected }) {
                BrowseCapabilities(source: source) { info, revision in
                    if info.remote == true {
                        RemoteList(key: source.key, revision: revision).id(revision)
                    } else { Text("此漫画源不提供网络收藏。").foregroundStyle(.secondary) }
                }.id(source.key)
            } else {
                Text("请启用支持网络收藏的漫画源。")
            }
        }
        .navigationTitle("网络收藏")
    }
}

private struct RemoteList: View {
    let key: String
    let revision: Int
    @ObservedObject private var sources = SourceStore.shared
    @StateObject private var job = SourceJob()
    @State private var info: RemoteFolders?
    @State private var folder: String?
    @State private var page = 0
    @State private var cursor = ""
    @State private var more = false
    @State private var books = [BrowseBook]()
    @State private var creating = false
    @State private var name = ""
    @State private var deleting = false
    @State private var syncing = false

    var body: some View {
        Section {
            if let info {
                if let folder, info.multiple {
                    Picker("文件夹", selection: Binding(get: { folder }, set: open)) {
                        ForEach(info.folders) { Text($0.title).tag($0.id) }
                    }.pickerStyle(.menu)
                }
                if folder != nil {
                    Button("同步到本地收藏") { syncing = true }.disabled(job.busy)
                }
                if info.canCreate {
                    Button("新建网络文件夹") { name = ""; creating = true }
                }
                if info.canDelete, let folder, folder != info.allId {
                    Button("删除网络文件夹", role: .destructive) { deleting = true }
                }
            }
            if let error = job.problem {
                BrowseProblem(key: key, problem: error, retry: reload)
            } else if job.busy { ProgressView("正在同步收藏") }
            else { Button("刷新", action: reload) }
        }
        .onAppear { reload() }
        .onDisappear(perform: job.stop)
        .sheet(isPresented: $syncing) {
            if let folder, let title = info?.folders.first(where: { $0.id == folder })?.title {
                SourceSheet(title: "同步到本地收藏") {
                    RemoteSync(key: key, folder: folder, title: title)
                }
            }
        }
        .alert("新建网络文件夹", isPresented: $creating) {
            TextField("文件夹名称", text: $name)
            Button("创建") {
                submit(SourceRequest(op: "remoteCreate", key: key, name: name.trimmingCharacters(in: .whitespacesAndNewlines)))
            }.disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("取消", role: .cancel) {}
        }
        .alert("从漫画源删除这个文件夹？", isPresented: $deleting) {
            Button("删除", role: .destructive) {
                submit(SourceRequest(op: "remoteDelete", key: key, folder: folder))
            }
            Button("取消", role: .cancel) {}
        }
        Section {
            ForEach(books, id: \.identity) { book in
                BrowseBookRow(book: book, revision: revision)
                    .contextMenu {
                        if info?.canModify == true, let folder, folder != info?.allId {
                            Button("取消网络收藏", role: .destructive) {
                                submit(SourceRequest(op: "remoteFavorite", key: key, id: book.id,
                                                     folder: folder, enabled: false, favoriteId: book.favoriteId))
                            }
                        }
                    }
            }
            if !job.busy && job.problem == nil {
                if books.isEmpty { Text("暂无网络收藏").foregroundStyle(.secondary) }
                if more { Button("加载更多", action: next) }
            }
        }
    }

    private func submit(_ request: SourceRequest) {
        job.start({ try await sources.browse(request, revision: revision) }) { (_: RemoteSaved) in reload() }
    }

    private func reload() {
        let request = SourceRequest(op: "remoteFolders", key: key)
        job.start({ try await sources.browse(request, revision: revision) }) { (result: RemoteFolders) in
            info = result
            if let choice = result.folders.first(where: { $0.id == folder }) ?? result.folders.first {
                open(choice.id)
            } else { folder = nil; books = []; more = false }
        }
    }

    private func open(_ id: String) {
        folder = id
        books = []
        more = false
        cursor = ""
        page = 0
        next()
    }

    private func next() {
        guard let folder else { return }
        let request = SourceRequest(op: "remoteList", key: key, page: page + 1, cursor: cursor, folder: folder)
        job.start({ try await sources.browse(request, revision: revision) }) { (result: BrowsePage) in
            guard folder == self.folder else { return }
            var seen = Set(books.map(\.identity))
            books += result.comics.filter { $0.key == key && seen.insert($0.identity).inserted }
            cursor = result.cursor
            more = result.more
            page += 1
        }
    }
}

private struct RemoteSync: View {
    let key, folder, title: String
    @ObservedObject private var store = SavedStore.shared
    @StateObject private var job = SourceJob()
    @State private var name = ""
    @State private var limited = false
    @State private var count = 20
    @State private var added: Int?

    var body: some View {
        let target = name.trimmingCharacters(in: .whitespacesAndNewlines)
        List {
            Section {
                LabeledContent("网络收藏夹", value: title)
                TextField("本地收藏夹名称", text: $name)
                Toggle("限制数量", isOn: $limited)
                if limited { Stepper("最多同步 \(count) 页", value: $count, in: 1...200) }
            } footer: {
                Text("仅添加新书，不会修改服务器或删除本地收藏。若已有同名文件夹，只有关联同一网络收藏夹时才会合并。")
            }
            Section {
                SourcePrimary(title: "确认同步", symbol: "arrow.down.circle") {
                    let request = SourceRequest(op: "syncFolder", key: key, folder: folder, name: target,
                                                limit: limited ? count : nil)
                    added = nil
                    job.start({ try await store.apply(request) }) { result in added = result.added }
                }
                .disabled(target.isEmpty || job.busy)
                SourceActivity(job: job)
                if let added { Text("同步完成，新增 \(added) 部作品。") }
            }
        }
        .onAppear { name = title }
    }
}
