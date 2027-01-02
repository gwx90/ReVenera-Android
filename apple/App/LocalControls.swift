import PDFKit
import SwiftUI

// Let SwiftUI resolve the module and collection in the window's language,
// including a language selected in Settings that differs from the OS.
extension LocalModule {
    var heading: Text {
        let label = Text(LocalizedStringKey(kind.label))
        switch kind {
        case .daily, .ranking:
            let scope = Text(LocalizedStringKey(collection.rawValue))
            return Text("\(label) · \(scope)")
        default: return label
        }
    }
}

struct ModuleForm: View {
    @Binding var layout: LocalLayout
    let current: () -> LocalLayout

    var body: some View {
        let canCopy = layout.canAdd(.ranking)
        Form {
            Section {
                Menu {
                    ForEach(LocalLayout.registered, id: \.self) { kind in
                        Button(LocalizedStringKey(kind.label)) { layout.add(kind) }.disabled(!layout.canAdd(kind))
                    }
                } label: { Label("添加模块", systemImage: "plus") }
                .disabled(layout.slots.count >= LocalLayout.maximumInstances)
                if layout.slots.count >= LocalLayout.maximumInstances {
                    Text("已达 \(LocalLayout.maximumInstances) 个模块的上限。移除后可继续添加。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Button("恢复默认") { layout = LocalLayout() }
            }
            ForEach($layout.slots) { $slot in
                Section {
                    Toggle(isOn: Binding(get: { slot.enabled }, set: { layout.setEnabled($0, for: slot.id) })) {
                        slot.heading
                    }
                    .accessibilityIdentifier("edit." + slot.kind.rawValue)
                    if slot.kind.online {
                        HomeSourceSettings(slot: $slot, current: current)
                    } else if slot.kind == .ranking || slot.kind == .daily {
                        Picker("来源", selection: $slot.collection) {
                            ForEach(LocalModule.Collection.allCases, id: \.self) { Text(LocalizedStringKey($0.rawValue)).tag($0) }
                        }
                    }
                    if slot.kind.online || slot.kind == .ranking || slot.kind == .daily {
                        Picker("显示方式", selection: $slot.style) {
                            ForEach(LocalModule.Style.allCases, id: \.self) { Text(LocalizedStringKey($0.rawValue)).tag($0) }
                        }
                        Picker("显示数量", selection: $slot.limit) {
                            ForEach(LocalModule.limits, id: \.self) { Text("\($0) 本").tag($0) }
                        }
                    }
                    if slot.kind == .ranking || slot.kind == .daily {
                        let name = Text(LocalizedStringKey(slot.collection.rawValue))
                        let prompt: LocalizedStringKey = slot.kind == .ranking ?
                            "允许这份榜单读取\(name)和阅读次数" : "允许每日推荐读取\(name)"
                        Toggle(prompt, isOn: Binding(get: { slot.authorized }, set: { slot.authorize($0) }))
                        if slot.kind == .ranking {
                            Text("按本机打开次数排序。更换来源后需重新授权。").font(.footnote).foregroundStyle(.secondary)
                        } else if slot.collection != .history {
                            Toggle("仅推荐未读漫画", isOn: $slot.unreadOnly)
                        }
                    }
                    HStack {
                        Button { layout.move(slot.id, by: -1) } label: {
                            Label("上移", systemImage: "arrow.up").frame(minWidth: Metric.target, minHeight: Metric.target)
                        }.disabled(layout.slots.first?.id == slot.id)
                        Button { layout.move(slot.id, by: 1) } label: {
                            Label("下移", systemImage: "arrow.down").frame(minWidth: Metric.target, minHeight: Metric.target)
                        }.disabled(layout.slots.last?.id == slot.id)
                        Spacer()
                        if slot.kind.repeatable {
                            Button { layout.duplicate(slot.id) } label: {
                                Label("复制", systemImage: "doc.on.doc").frame(minWidth: Metric.target, minHeight: Metric.target)
                            }.disabled(!slot.enabled || !canCopy)
                        }
                        Button(role: .destructive) {
                            layout.remove(slot.id)
                        } label: {
                            Label("移除", systemImage: "trash").frame(minWidth: Metric.target, minHeight: Metric.target)
                        }
                    }
                    .buttonStyle(.borderless)
                    .labelStyle(.iconOnly)
                    .controlSize(.large)
                }
            }
        }
        #if os(macOS)
        .formStyle(.grouped)
        #endif
    }
}

struct LocalCover: View {
    let book: ShelfTitle
    var mark: PageMark?
    @State private var image: Image?

    var body: some View {
        Color.clear.aspectRatio(Metric.coverRatio, contentMode: .fit)
            .overlay {
                if let image { image.resizable().scaledToFit() }
                else if book.file == nil { CoverArt(sourceKey: book.id.source, comicID: book.id.comic) }
                else { Image(systemName: "doc.richtext").font(.title).foregroundStyle(.secondary) }
            }
            .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
            .accessibilityHidden(true)
            .task(id: book.id) {
                image = nil
                guard let file = book.file else { return }
                let point = mark
                let result = await Task.detached(priority: .utility) { () -> Image? in
                    if book.isArchive {
                        guard let index = try? ComicFile.index(file),
                              let cg = try? ComicFile.image(file, key: point?.key ?? index.cover, pixels: 640) else { return nil }
                        return Image(decorative: cg, scale: 1)
                    }
                    guard let thumbnail = PDFDocument(url: file)?.page(at: point?.page ?? 0)?.thumbnail(
                        of: CGSize(width: 480, height: 640), for: .mediaBox) else { return nil }
                    #if os(macOS)
                    return Image(nsImage: thumbnail)
                    #else
                    return Image(uiImage: thumbnail)
                    #endif
                }.value
                if !Task.isCancelled { image = result }
            }
    }
}

/// Both local books and source results keep the same Dynamic Type layout.
struct ModuleBooks<Book: Identifiable, Item: View>: View {
    let style: LocalModule.Style
    let books: [Book]
    @ViewBuilder let item: (Book) -> Item
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        switch style {
        case .list:
            VStack(spacing: 0) {
                ForEach(books) { book in
                    if book.id != books.first?.id { Divider() }
                    item(book)
                }
            }.readingSurface()
        case .grid:
            LazyVGrid(columns: [GridItem(.adaptive(minimum: textSize.isAccessibilitySize ? 220 : 140),
                                        spacing: Space.inset)], spacing: Space.inset) {
                ForEach(books) { item($0) }
            }
        case .carousel:
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: Space.item) {
                    ForEach(books) { item($0).frame(width: textSize.isAccessibilitySize ? 220 : 144) }
                }
            }
        }
    }
}

struct LocalPanel: View {
    let slot: LocalModule
    @ObservedObject var library: ReaderLibrary
    let open: (ShelfTitle) -> Void
    let edit: () -> Void
    let current: () -> LocalLayout
    let editing: () -> Bool
    @State private var batch: Int32 = 0
    @State private var day = LocalModule.day(Date())
    @Environment(\.scenePhase) private var phase

    var body: some View {
        let result = library.titles(in: slot, current: current(), day: day, batch: batch)
        let titles = result.books
        VStack(alignment: .leading, spacing: Space.item) {
            HStack {
                slot.heading.font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
                Spacer()
                if result.hasNextBatch {
                    Button {
                        guard current().permits("refresh", for: slot, editing: editing()) else { return }
                        batch = batch == .max ? 0 : batch + 1
                    } label: {
                        Label("换一批", systemImage: "arrow.clockwise")
                            .frame(minWidth: Metric.target, minHeight: Metric.target).contentShape(Rectangle())
                    }.labelStyle(.iconOnly).accessibilityIdentifier("module.refresh." + slot.id)
                }
            }
            if !slot.authorized {
                Button(action: edit) { Label("配置读取权限", systemImage: "lock") }
            } else if titles.isEmpty {
                Text("当前来源中没有符合条件的漫画。").foregroundStyle(.secondary)
                Button("修改来源", action: edit)
            } else {
                ModuleBooks(style: slot.style, books: titles) { book in
                    item(book, titles: titles, list: slot.style == .list)
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in updateDay() }
        .onChange(of: phase) { if $0 == .active { updateDay() } }
        .onChange(of: slot) { _ in batch = 0 }
    }

    private func updateDay() {
        let today = LocalModule.day(Date())
        if day != today { day = today; batch = 0 }
    }

    private func item(_ book: ShelfTitle, titles: [ShelfTitle], list: Bool) -> some View {
        Button {
            if let live = library.moduleBook(book.id, in: slot, current: current(), day: LocalModule.day(Date()),
                                             batch: batch, editing: editing()) { open(live) }
        } label: {
            let layout = list ? AnyLayout(HStackLayout(spacing: Space.item)) :
                AnyLayout(VStackLayout(alignment: .leading, spacing: Space.related))
            layout {
                LocalCover(book: book).frame(width: list ? Metric.thumbnail : nil)
                VStack(alignment: .leading, spacing: Space.tight) {
                    Text(book.name).font(ReadingFont.title).lineLimit(2)
                    if slot.kind == .ranking, let rank = titles.firstIndex(of: book) {
                        Text("第 \(rank + 1) 名 · 打开 \(library.opens(book.id)) 次")
                            .font(ReadingFont.note).foregroundStyle(.secondary)
                    }
                }
                if list { Spacer() }
            }
            .padding(list ? Space.item : 0)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// Selection is staged locally. Cancelling or dismissing the sheet cannot change the library.
struct HistoryCleaner: View {
    @ObservedObject var library: ReaderLibrary
    @Environment(\.dismiss) private var dismiss
    @State private var selected = Set<TitleID>()
    @State private var confirming = false

    var body: some View {
        NavigationStack {
            List {
                Button("全选") { selected = Set(library.recent.map(\.id)) }
                ForEach(library.recent) { book in
                    Toggle(book.name, isOn: Binding(get: { selected.contains(book.id) }, set: {
                        if $0 { selected.insert(book.id) } else { selected.remove(book.id) }
                    }))
                }
            }
            .navigationTitle("管理阅读历史")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("清除所选", role: .destructive) { confirming = true }.disabled(selected.isEmpty)
                        .confirmationDialog("清除 \(selected.count) 本漫画的历史、阅读次数和进度？书库文件与收藏都会保留。",
                                            isPresented: $confirming, titleVisibility: .visible) {
                            Button("清除记录", role: .destructive) {
                                library.clearProgress(selected)
                                dismiss()
                            }
                        }
                }
            }
        }
        #if os(macOS)
        .frame(minWidth: 400, minHeight: 400)
        #endif
    }
}

struct BookManagement: View {
    let book: ShelfTitle
    @ObservedObject var library: ReaderLibrary
    @State private var editingName = false
    @State private var name = ""
    @State private var clear = false
    @State private var remove = false
    @State private var failure = false

    var body: some View {
        VStack(spacing: Space.item) {
            if let file = book.file {
                if book.name != file.deletingPathExtension().lastPathComponent {
                    Text(file.lastPathComponent).font(ReadingFont.note).foregroundStyle(.secondary)
                }
                Button("编辑书名") {
                    name = book.name
                    editingName = true
                }
                .alert("编辑书名", isPresented: $editingName) {
                    TextField("书名", text: $name)
                    Button("保存") { library.rename(book.id, to: name) }
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    if library.hasCustomTitle(book.id) {
                        Button("恢复原书名") { library.rename(book.id, to: nil) }
                    }
                    Button("取消", role: .cancel) {}
                } message: { Text("只更改书库中显示的名称。原文件名、收藏和阅读进度都会保留。") }
            }
            if library.hasRead(book.id) || library.lastPage(book) > 0 {
                Button("清除阅读记录", role: .destructive) { clear = true }
                    .confirmationDialog("清除《\(book.name)》的阅读历史、次数和进度？书库文件与收藏都会保留。",
                                        isPresented: $clear, titleVisibility: .visible) {
                        Button("清除记录", role: .destructive) { library.clearProgress([book.id]) }
                    }
            }
            if book.file != nil {
                Button("从书库移除", role: .destructive) { remove = true }
                    .confirmationDialog("删除《\(book.name)》的书库副本、收藏和阅读记录？外部原件会保留。",
                                        isPresented: $remove, titleVisibility: .visible) {
                        Button("删除书库副本", role: .destructive) {
                            do { try library.removeCopy(book) } catch { failure = true }
                        }
                    }
                    .alert("无法删除书库副本，请检查文件权限。", isPresented: $failure) { Button("好") {} }
            }
        }
    }
}
