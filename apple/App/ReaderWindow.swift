import SwiftUI
import UniformTypeIdentifiers

struct ReaderWindow: View {
    @EnvironmentObject private var library: ReaderLibrary
    @ObservedObject private var preferences = PreferenceCenter.shared
    @Environment(\.horizontalSizeClass) private var size
    @Environment(\.readingColors) private var colors
    @Environment(\.readingReducedMotion) private var reducedMotion
    @SceneStorage private var saved: Data?
    @State private var navigation = ReaderNavigation()
    @State private var restored = false
    @State private var columns = NavigationSplitViewVisibility.all
    @State private var editing = false
    @State private var choosing = false
    @State private var folder = false
    @State private var importing = false
    @State private var error: String?
    @State private var reading: ShelfTitle?

    init(demo: Bool) {
        _saved = SceneStorage(demo ? "reader.demo.v1" : "reader.navigation.v1")
    }

    var body: some View {
        Group {
            if !restored {
                ProgressView().onAppear {
                    if saved != nil, !ProcessInfo.processInfo.arguments.contains("-freshScene") {
                        navigation = ReaderNavigation.restore(saved, valid: library.ids)
                    } else {
                        let start = preferences.model.start
                        if let tab = ReaderTab(rawValue: start) { navigation.active = tab }
                        else if start == "library" { navigation.activePath = [.shelf(.local)] }
                        else if start == "follow" { navigation.activePath = [.shelf(.updates)] }
                        else if start == "history" { navigation.activePath = [.shelf(.history)] }
                    }
                    restored = true
                }
            } else if UIDevice.current.userInterfaceIdiom == .pad {
                GeometryReader { window in
                    // A 683 pt tiled window can still have a regular size class.
                    // An expanded overlay sidebar would block the book controls.
                    if size == .regular && ReadingLayout(width: window.size.width, largeText: false).fitsColumns {
                        split
                    } else {
                        tabs.environment(\.horizontalSizeClass, .compact)
                    }
                }
            } else {
                tabs
            }
        }
        .tint(preferences.tint ?? colors.accent)
        .transaction { if reducedMotion { $0.disablesAnimations = true } }
        .onChange(of: navigation) { state in
            if restored, !library.privateReading() { saved = try? JSONEncoder().encode(state) }
        }
        .onChange(of: library.ids) { _ in
            if let current = reading, library.book(current.id) == nil { reading = nil }
            navigation = ReaderNavigation.restore(try? JSONEncoder().encode(navigation), valid: library.ids)
        }
        .sheet(isPresented: $editing) {
            HomeOptions(library: library)
        }
        .fullScreenCover(item: $reading) { title in
            DocumentScreen(title: title)
        }
        .fileImporter(isPresented: $choosing, allowedContentTypes: folder ? [.folder] : ComicFile.types,
                      allowsMultipleSelection: !folder) { result in
            let tab = navigation.active
            importing = true
            Task {
                defer { importing = false }
                do {
                    let urls = try result.get()
                    guard !urls.isEmpty else { return }
                    let outcome = await library.importBooks(urls, folder: folder)
                    if outcome.added.count == 1, let id = outcome.added.first {
                        navigation[tab].path.append(.work(id))
                    } else if !outcome.added.isEmpty {
                        navigation.active = .home
                        navigation.activePath = [.shelf(.local)]
                    }
                    self.error = outcome.error
                } catch let problem as CocoaError where problem.code == .userCancelled {
                    return
                } catch {
                    self.error = "请检查文件权限，然后重新选择漫画。"
                }
            }
        }
        .overlay { if importing { ProgressView("正在导入").padding().readingSurface() } }
        .alert("无法导入漫画", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("好", role: .cancel) { error = nil }
        } message: { Text(error ?? "") }
    }

    private var split: some View {
        // Keep each tab's scroll view and search controller alive. The split
        // view needs its stack as the direct detail to host the toolbar.
        TabView(selection: $navigation.active) {
            ForEach(ReaderTab.allCases) { tab in
                NavigationSplitView(columnVisibility: $columns) {
                    sidebar
                } detail: {
                    stack(tab, wide: true)
                }
                .navigationSplitViewStyle(.balanced)
                .toolbar(.hidden, for: .tabBar)
                .tag(tab)
            }
        }
    }

    @ViewBuilder private var tabs: some View {
        if #available(iOS 18, *) {
            TabView(selection: $navigation.active) {
                ForEach(ReaderTab.allCases.dropLast()) { tab in
                    Tab(LocalizedStringKey(tab.title), systemImage: tab.icon, value: tab) { stack(tab) }
                }
                Tab("搜索", systemImage: "magnifyingglass", value: ReaderTab.search, role: .search) { stack(.search) }
            }
        } else {
            TabView(selection: $navigation.active) {
                ForEach(ReaderTab.allCases) { tab in
                    stack(tab).tabItem { Label(LocalizedStringKey(tab.title), systemImage: tab.icon) }.tag(tab)
                }
            }
        }
    }

    private var sidebar: some View {
        // These are independent destinations. A selection-bound sidebar list would
        // ask the split view to pop its detail stack whenever a row is selected.
        List {
            ForEach(ReaderTab.allCases) { tab in
                let selected = navigation.active == tab
                Button {
                    if selected { navigation.activePath = [] }
                    else { navigation.active = tab }
                } label: {
                    Label(LocalizedStringKey(tab.title), systemImage: tab.icon)
                        .fontWeight(selected ? .semibold : .regular)
                        .symbolVariant(selected ? .fill : .none)
                }
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("tab." + tab.rawValue)
                .listRowBackground(Capsule().fill(colors.accent.opacity(selected ? 0.14 : 0)))
            }
            Section("书库") {
                ForEach(ShelfLink.allCases) { link in
                    Button {
                        navigation.active = .home
                        navigation.activePath = [.shelf(link)]
                    } label: { Label(LocalizedStringKey(link.title), systemImage: link.icon) }
                    .accessibilityIdentifier("sidebar." + link.rawValue)
                }
            }
        }
        .listStyle(.sidebar)
        .navigationTitle("ReVenera")
    }

    private func stack(_ tab: ReaderTab, wide: Bool = false) -> some View {
        let trail = Binding(get: { navigation[tab] }, set: { updated in
            // A disappearing split detail may write an empty path as the sidebar selection changes.
            guard navigation.active == tab else { return }
            navigation[tab] = updated
        })
        return NavigationStack(path: trail.path) {
            LibraryScreens(tab: tab, trail: trail, wide: wide, editing: $editing,
                           edit: { editing = true }, pick: pick,
                           resume: { reading = $0 })
                .navigationDestination(for: ReaderRoute.self) { route in
                    switch route {
                    case let .work(id):
                        if let book = library.book(id) {
                            WorkScreen(book: book) {
                                if book.file == nil { library.record(book.id) }
                                reading = book
                            }
                        } else {
                            Text("这本漫画已不可用")
                        }
                    case let .shelf(link):
                        ShelfScreen(link: link, trail: trail, edit: { editing = true }, pick: pick,
                                    pickFolder: { if !importing { folder = true; choosing = true } },
                                    resume: { reading = $0 })
                    case let .category(name):
                        TitleList(books: library.visible.filter { $0.origin == name }, trail: trail)
                            .searchable(text: trail.query, prompt: "在此分类中搜索")
                            .navigationTitle(name)
                    }
                }
        }
    }

    private func pick() {
        if !importing { folder = false; choosing = true }
    }
}

private struct HomeOptions: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var library: ReaderLibrary
    @State private var original: LocalLayout
    @State private var draft: LocalLayout

    init(library: ReaderLibrary) {
        self.library = library
        _draft = State(initialValue: library.layout)
        _original = State(initialValue: library.layout)
    }

    var body: some View {
        NavigationStack {
            VStack {
                if original != library.layout {
                    Text("另一个窗口已更改首页，请重新载入后再编辑。")
                    Button("重新载入") { original = library.layout; draft = library.layout }
                }
                if !library.canEditLayout {
                    Text("无法读取已存布局，暂用默认布局。原布局已保留。")
                }
                ModuleForm(layout: $draft, current: { library.layout }).disabled(!library.canEditLayout)
            }
            .navigationTitle("首页模块")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }.accessibilityIdentifier("edit.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        library.modules(draft)
                        dismiss()
                    }.accessibilityIdentifier("edit.done").disabled(!library.canEditLayout || original != library.layout)
                }
            }
        }
    }
}
