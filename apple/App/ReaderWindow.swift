import SwiftUI
import UniformTypeIdentifiers

struct ReaderWindow: View {
    @EnvironmentObject private var library: ReaderLibrary
    @Environment(\.horizontalSizeClass) private var size
    @Environment(\.readingColors) private var colors
    @Environment(\.readingReducedMotion) private var reducedMotion
    @SceneStorage private var saved: Data?
    @State private var navigation = ReaderNavigation()
    @State private var restored = false
    @State private var columns = NavigationSplitViewVisibility.all
    @State private var editing = false
    @State private var choosing = false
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
                    if !ProcessInfo.processInfo.arguments.contains("-freshScene") {
                        navigation = ReaderNavigation.restore(saved, valid: library.ids)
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
        .tint(colors.accent)
        .transaction { if reducedMotion { $0.disablesAnimations = true } }
        .onChange(of: navigation) { state in
            if restored { saved = try? JSONEncoder().encode(state) }
        }
        .onChange(of: library.disabledSources) { _ in
            navigation = ReaderNavigation.restore(try? JSONEncoder().encode(navigation), valid: library.ids)
        }
        .sheet(isPresented: $editing) {
            HomeOptions(library: library)
        }
        .fullScreenCover(item: $reading) { title in
            DocumentScreen(title: title)
        }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.pdf]) { result in
            let tab = navigation.active
            importing = true
            Task {
                defer { importing = false }
                do {
                    let id = try await library.importPDF(result.get())
                    navigation[tab].path.append(.work(id))
                } catch let problem as CocoaError where problem.code == .fileWriteFileExists {
                    error = "书库中已有同名文件。请更名后再试。"
                } catch let problem as CocoaError where problem.code == .userCancelled {
                    return
                } catch {
                    self.error = "请检查文件权限、可用空间，选择未加密且可以打开的 PDF。"
                }
            }
        }
        .overlay { if importing { ProgressView("正在导入").padding().readingSurface() } }
        .alert("无法导入漫画", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("好", role: .cancel) { error = nil }
        } message: { Text(error ?? "") }
    }

    private var split: some View {
        let tab = navigation.active
        return NavigationSplitView(columnVisibility: $columns) {
            sidebar
        } detail: {
            stack(tab, wide: true)
        }
        .navigationSplitViewStyle(.balanced)
        // On iPadOS 26 a split controller can retain the searched detail
        // after its root changes. Scope it to the destination, while keeping
        // column visibility and each path in the window above it.
        .id(tab)
    }

    @ViewBuilder private var tabs: some View {
        if #available(iOS 18, *) {
            TabView(selection: $navigation.active) {
                ForEach(ReaderTab.allCases.dropLast()) { tab in
                    Tab(tab.title, systemImage: tab.icon, value: tab) { stack(tab) }
                }
                Tab("搜索", systemImage: "magnifyingglass", value: ReaderTab.search, role: .search) { stack(.search) }
            }
        } else {
            TabView(selection: $navigation.active) {
                ForEach(ReaderTab.allCases) { tab in
                    stack(tab).tabItem { Label(tab.title, systemImage: tab.icon) }.tag(tab)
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
                    Label(tab.title, systemImage: tab.icon)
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
                    } label: { Label(link.title, systemImage: link.icon) }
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
            LibraryScreens(tab: tab, trail: trail, wide: wide, edit: { editing = true }, pick: pick)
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
                        ShelfScreen(link: link, trail: trail, edit: { editing = true }, pick: pick)
                    case let .category(name):
                        TitleList(books: library.visible.filter { $0.origin == name }, trail: trail)
                            .searchable(text: trail.query, prompt: "在此分类中搜索")
                            .navigationTitle(name)
                    }
                }
        }
    }

    private func pick() {
        if !importing { choosing = true }
    }
}

private struct HomeOptions: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var library: ReaderLibrary
    @State private var shortcuts: Bool
    @State private var recent: Bool

    init(library: ReaderLibrary) {
        self.library = library
        _shortcuts = State(initialValue: library.showsShortcuts)
        _recent = State(initialValue: library.showsRecent)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("首页模块") {
                    Toggle("快捷入口", isOn: $shortcuts).accessibilityIdentifier("edit.shortcuts")
                    Toggle("最近阅读", isOn: $recent)
                }
                Button("恢复默认") { recent = true; shortcuts = true }
            }
            .navigationTitle("自定义首页")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }.accessibilityIdentifier("edit.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        library.configure(shortcuts: shortcuts, recent: recent)
                        dismiss()
                    }.accessibilityIdentifier("edit.done")
                }
            }
        }
    }
}
