import SwiftUI

struct SavedActions: View {
    let detail: BrowseDetail
    @State private var downloading = false

    var body: some View {
        Section {
            FavoriteMenu(book: detail.book, chapters: detail.chapters, updateTime: detail.updateTime)
            if detail.remote == true {
                NavigationLink {
                    RemoteMembership(book: detail.book)
                } label: { Label("网络收藏", systemImage: "cloud") }
                .accessibilityIdentifier("saved.remote")
            }
            if !detail.chapters.isEmpty {
                Button { downloading = true } label: {
                    Label("下载章节", systemImage: "arrow.down.circle")
                }
                .accessibilityIdentifier("saved.download")
                .sheet(isPresented: $downloading) {
                    SourceSheet(title: "下载章节") { DownloadSelection(detail: detail) }
                }
            }
        }
    }
}

struct FavoriteMenu: View {
    let book: BrowseBook
    var chapters = [BrowseChapter]()
    var updateTime: String?
    @ObservedObject private var store = SavedStore.shared
    @State private var creating = false
    @State private var folder = ""

    var body: some View {
        if let library = store.value {
            let folders = library.containing(book)
            Menu {
                ForEach(library.folders, id: \.self) { name in
                    if folders.contains(name) {
                        Button(role: .destructive) {
                            store.send(SourceRequest(op: "unfavorite", key: book.key, id: book.id, folder: name))
                        } label: { Label("移出" + name, systemImage: "star.slash") }
                    } else {
                        Button { add(name) } label: {
                            Label("加入" + name, systemImage: "folder")
                        }.accessibilityIdentifier("saved.add." + name)
                    }
                }
                Button { folder = ""; creating = true } label: {
                    Label("新建文件夹并收藏", systemImage: "folder.badge.plus")
                }
            } label: {
                Label(folders.isEmpty ? "收藏到文件夹" : "已收藏 · " + folders.joined(separator: "、"),
                      systemImage: folders.isEmpty ? "star" : "star.fill")
            }
            .accessibilityIdentifier("saved.favorite")
            .alert("新建文件夹并收藏", isPresented: $creating) {
                TextField("文件夹名称", text: $folder)
                Button("创建") {
                    let name = folder.trimmingCharacters(in: .whitespacesAndNewlines)
                    Task {
                        if (try? await store.apply(SourceRequest(op: "folder", folder: name))) != nil { add(name) }
                    }
                }.disabled(folder.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("取消", role: .cancel) {}
            }
        }
        SavedStatus()
    }

    private func add(_ folder: String) {
        store.send(SourceRequest(op: "favorite", book: book, chapters: chapters, folder: folder, copy: true, updateTime: updateTime))
    }
}

struct FavoriteSettings: View {
    @ObservedObject private var store = SavedStore.shared
    @AppStorage("saved.openBook") private var direct = false

    var body: some View {
        if let library = store.value {
            Picker("阅读后移动到", selection: Binding(get: { library.order }, set: {
                store.send(SourceRequest(op: "order", order: $0))
            })) {
                Text("保持不动").tag("keep")
                Text("开头").tag("first")
                Text("末尾").tag("last")
            }.pickerStyle(.menu).accessibilityIdentifier("saved.order")
            Picker("点按收藏", selection: $direct) {
                Text("查看详情").tag(false)
                Text("直接阅读").tag(true)
            }.pickerStyle(.menu)
        }
    }
}

struct SavedFavorites: View {
    @ObservedObject var local: ReaderLibrary
    let showLocal: (ShelfTitle) -> Void
    let readLocal: (ShelfTitle) -> Void
    @ObservedObject private var store = SavedStore.shared
    @ObservedObject private var sources = SourceStore.shared
    @AppStorage("saved.openBook") private var direct = false
    @State private var selected = ""
    @State private var query = ""
    @State private var sortByTitle = false
    @State private var reading: SavedLaunch?
    @State private var detail: BrowseIdentity?
    @State private var editing = false
    @State private var deleting = false
    @State private var original = ""
    @State private var input = ""

    var body: some View {
        List {
            SavedStatus()
            if let library = store.value {
                let folder = library.folders.contains(selected) ? selected : ""
                Section {
                    NavigationLink { SavedRemote() } label: { Label("网络收藏", systemImage: "cloud") }
                    NavigationLink { SavedDownloads() } label: { Label("下载管理", systemImage: "arrow.down.circle") }
                        .accessibilityIdentifier("saved.downloads")
                }
                Section {
                    folders(library, folder)
                    TextField("搜索收藏、来源或标签", text: $query)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("saved.search")
                    let entries = filtered(library, folder)
                    if entries.isEmpty {
                        Text(query.isEmpty ? "还没有收藏" : "没有找到匹配的收藏").foregroundStyle(.secondary)
                    }
                    ForEach(entries, id: \.book.identity) { item in
                        row(item, library: library, canSort: !sortByTitle && query.isEmpty && !folder.isEmpty)
                    }
                }
                Section("收藏设置") { FavoriteSettings() }
            } else if !local.favorites.isEmpty {
                ForEach(local.favorites) { book in
                    Button(book.name) { showLocal(book) }
                }
            }
        }
        .savedReader($reading)
        .sheet(isPresented: Binding(get: { detail != nil }, set: { if !$0 { detail = nil } })) {
            if let detail { SourceSheet(title: "作品详情") { BrowseDetailPage(identity: detail) } }
        }
        .alert(original.isEmpty ? "新建文件夹" : "重命名文件夹", isPresented: $editing) {
            TextField("文件夹名称", text: $input)
            Button("保存", action: editFolder)
                .disabled(input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("取消", role: .cancel) {}
        }
        .alert("删除文件夹？", isPresented: $deleting) {
            Button("删除", role: .destructive) {
                store.send(SourceRequest(op: "removeFolder", folder: original))
                selected = ""
            }
            Button("取消", role: .cancel) {}
        } message: { Text("其中的作品将移至默认收藏。") }
    }

    private func editFolder() {
        let name = input.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = SourceRequest(op: "folder", folder: original.isEmpty ? name : original,
                                    name: original.isEmpty ? nil : name)
        Task {
            if (try? await store.apply(request)) != nil { selected = name }
        }
    }

    private func filtered(_ library: SavedLibrary, _ folder: String) -> [SavedFavorite] {
        let rows = library.inFolder(folder).filter { item in
            if item.book.local {
                guard let title = local.book(item.book.localID), local.isFavorite(title.id) else { return false }
                return title.savedBook.matches(query, origin: title.origin)
            }
            return item.book.matches(query, origin: sources.state?.item(item.book.key)?.name ?? item.book.key)
        }
        if sortByTitle {
            return rows.sorted { title($0.book).localizedStandardCompare(title($1.book)) == .orderedAscending }
        }
        return rows
    }

    private func title(_ book: BrowseBook) -> String {
        book.local ? (local.book(book.localID)?.name ?? book.title) : book.title
    }

    private func folders(_ library: SavedLibrary, _ folder: String) -> some View {
        HStack(spacing: Space.item) {
            Picker("文件夹", selection: Binding(get: { folder }, set: { selected = $0 })) {
                Text("全部收藏").tag("")
                ForEach(library.folders, id: \.self) { Text($0).tag($0) }
            }.pickerStyle(.menu)
            Spacer()
            Menu {
                Picker("排序", selection: $sortByTitle) {
                    Text("自定顺序").tag(false)
                    Text("按书名").tag(true)
                }
                Button("新建文件夹") { input = ""; original = ""; editing = true }
                if !folder.isEmpty && folder != library.folders.first {
                    Button("重命名文件夹") { input = folder; original = folder; editing = true }
                    Button("删除文件夹", role: .destructive) { original = folder; deleting = true }
                }
            } label: { Label("排序和文件夹", systemImage: "ellipsis.circle") }
            .labelStyle(.iconOnly).accessibilityLabel("排序和文件夹")
        }
    }

    private func row(_ item: SavedFavorite, library: SavedLibrary, canSort: Bool) -> some View {
        let book = item.book
        return HStack(spacing: Space.item) {
            Button { open(book, read: direct) } label: {
                HStack(spacing: Space.item) {
                    if book.local, let copy = local.book(book.localID) {
                        LocalCover(book: copy).frame(width: Metric.thumbnail)
                    } else if !book.cover.isEmpty {
                        BrowsePicture(key: book.key, reference: book.cover, revision: sources.revision(book.key))
                            .frame(width: Metric.thumbnail, height: Metric.thumbnail / Metric.coverRatio)
                    }
                    VStack(alignment: .leading, spacing: Space.tight) {
                        Text(title(book)).font(ReadingFont.title)
                        Text(origin(book) + " · " + library.containing(book).joined(separator: "、"))
                            .font(ReadingFont.metadata).foregroundStyle(.secondary)
                        if item.updated { Label("有更新", systemImage: "bell.badge").font(ReadingFont.note) }
                    }
                    Spacer()
                }.contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("saved.book." + book.key + "." + book.id)
            Menu {
                Button("直接阅读") { open(book, read: true) }
                Button("查看详情") { open(book, read: false) }
                if !book.local {
                    if library.offline(book) != nil {
                        Button("离线阅读") { reading = SavedLaunch(book: book, offline: true) }
                    }
                    Button(item.following ? "取消追更" : "加入追更") {
                        store.send(SourceRequest(op: "follow", key: book.key, id: book.id, enabled: !item.following))
                    }
                }
                if canSort { reorder(item, library: library) }
                if selected.isEmpty {
                    ForEach(library.favorites.filter { $0.book.identity == book.identity }, id: \.folder) { entry in
                        Menu(entry.folder) { transfer(entry, library: library) }
                    }
                } else { transfer(item, library: library) }
            } label: {
                Label("管理" + title(book), systemImage: "ellipsis.circle")
            }
            .labelStyle(.iconOnly)
            .buttonStyle(.borderless)
            .frame(minWidth: Metric.target, minHeight: Metric.target)
        }.padding(.vertical, Space.tight)
    }

    private func origin(_ book: BrowseBook) -> String {
        if book.local { return "本地漫画" }
        return sources.state?.item(book.key)?.name ?? book.key
    }

    @ViewBuilder private func transfer(_ item: SavedFavorite, library: SavedLibrary) -> some View {
        let available = library.folders.filter { !library.containing(item.book).contains($0) }
        if !available.isEmpty {
            Menu("移动到") {
                ForEach(available, id: \.self) { folder in
                    Button(folder) { store.send(item.move(to: folder)) }
                }
            }
            Menu("复制到") {
                ForEach(available, id: \.self) { folder in
                    Button(folder) { store.send(item.move(to: folder, copy: true)) }
                }
            }
        }
        Button("移出" + item.folder, role: .destructive) { store.send(item.removal) }
    }

    @ViewBuilder private func reorder(_ item: SavedFavorite, library: SavedLibrary) -> some View {
        let items = library.inFolder(item.folder)
        if let index = items.firstIndex(where: { $0.book.identity == item.book.identity }), items.count > 1 {
            Button("上移") { move(item, to: index - 1) }.disabled(index == 0)
            Button("下移") { move(item, to: index + 1) }.disabled(index + 1 == items.count)
        }
    }

    private func move(_ item: SavedFavorite, to index: Int) {
        store.send(SourceRequest(op: "reorder", key: item.book.key, id: item.book.id, folder: item.folder, index: index))
    }

    private func open(_ book: BrowseBook, read: Bool) {
        if book.local, let copy = local.book(book.localID) {
            if read { readLocal(copy) } else { showLocal(copy) }
        } else if read {
            let preferOffline = sources.state?.item(book.key)?.enabled != true && store.value?.offline(book) != nil
            reading = SavedLaunch(book: book, offline: preferOffline)
        } else { detail = book.identity }
    }
}
