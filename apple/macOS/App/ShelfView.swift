#if DEBUG
import SwiftUI

extension Panel {
    var sidebarTitle: String {
        if component == "ContinueReading" { return "继续阅读" }
        guard let sourceKey else { return "首页布局" }
        return "本周热门 · \(sourceName(sourceKey))"
    }

    var symbol: String {
        switch component {
        case "ContinueReading": return "book"
        case "ComicGrid": return "square.grid.2x2"
        default: return "list.number"
        }
    }
}

struct ShelfView: View {
    @State private var shelf: ShelfWindow
    @SceneStorage("revenera.mac.window.v1") private var location: Data?
    @State private var restored = false
    @Environment(\.opaqueControls) private var opaque
    @Environment(\.readingReducedMotion) private var reducedMotion
    @Environment(\.openWindow) private var openWindow

    init(workspace: MacWorkspace) {
        _shelf = State(initialValue: ShelfWindow(workspace: workspace))
    }

    var body: some View {
        NavigationSplitView {
            sidebar.navigationSplitViewColumnWidth(min: 184, ideal: 216, max: 320)
        } detail: {
            detail
                .frame(minWidth: 360)
                .toolbar { toolbar }
        }
        .frame(minWidth: 600, minHeight: 420)
        .focusedSceneValue(\.shelf, shelf)
        .onAppear {
            guard !restored else { return }
            #if DEBUG
            if MacReview.enabled { MacReview.emit("STEP shelf appeared") }
            else { shelf.restore(location) }
            #else
            shelf.restore(location)
            #endif
            restored = true
        }
        .onChange(of: shelf.snapshot) { _, snapshot in
            #if DEBUG
            if MacReview.enabled { return }
            #endif
            if restored { location = snapshot }
        }
        .onChange(of: shelf.workspace.layout.current.revision) { _, _ in shelf.reconcile() }
        .sheet(isPresented: Binding(get: { shelf.draft != nil }, set: { if !$0 { shelf.draft = nil } })) {
            LayoutEditor(shelf: shelf, names: Dictionary(uniqueKeysWithValues: shelf.workspace.initial.panels.map { ($0.id, $0.sidebarTitle) }))
        }
        .alert("无法完成操作", isPresented: Binding(
            get: { shelf.problem != nil }, set: { if !$0 { shelf.problem = nil } }
        )) {
            Button("好", role: .cancel) { shelf.problem = nil }
        } message: { Text(shelf.problem ?? "") }
        .transaction { if reducedMotion { $0.disablesAnimations = true } }
        #if DEBUG
        .preferredColorScheme(MacReview.enabled ? (shelf.reviewDark ? .dark : .light) : nil)
        .background {
            if MacReview.enabled {
                ReviewWindow(shelf: shelf) { openWindow(id: "shelf") }
            }
        }
        #endif
    }

    private var selection: Binding<ShelfSelection?> {
        Binding(get: { shelf.selection }, set: { if let item = $0 { shelf.select(item) } })
    }

    private var sidebar: some View {
        let entries = shelf.charts
        return List(selection: selection) {
            Section("浏览") {
                Label("首页", systemImage: "house")
                    .tag(ShelfSelection.home)
                    .accessibilityIdentifier("shelf.home")
                ForEach(shelf.panels) { panel in
                    Label(panel.sidebarTitle, systemImage: panel.symbol)
                        .tag(ShelfSelection.panel(panel.id))
                        .accessibilityIdentifier("shelf.\(panel.id)")
                }
            }
            if !entries.isEmpty {
                Section("上榜作品") {
                    ForEach(entries) { item in
                        HStack(spacing: Space.related) {
                            BookCover(book: item.book, radius: Space.tight).frame(width: Space.section)
                            VStack(alignment: .leading, spacing: Space.tight) {
                                Text(item.book.title).font(ReadingFont.title)
                                Text(sourceName(item.book.sourceKey))
                                    .font(ReadingFont.note)
                            }
                        }
                        .padding(.vertical, Space.tight)
                        .accessibilityElement(children: .combine)
                        .tag(ShelfSelection.book(item.id))
                        .accessibilityIdentifier("shelf.book.\(item.id)")
                    }
                }
            }
        }
        .listStyle(.sidebar)
    }

    @ViewBuilder private var detail: some View {
        if let destination = shelf.destination {
            BookView(destination: destination)
                .id(destination.book)
        } else if shelf.panels.isEmpty {
            ContentUnavailableView {
                Label("首页没有显示模块", systemImage: "rectangle.stack")
            } description: {
                Text("可以重新打开已隐藏的模块，或切换场景。")
            } actions: {
                Button("编辑首页布局…") { shelf.edit() }.disabled(!shelf.canEdit)
            }
            .navigationTitle("首页")
        } else {
            let panels = shelf.visible
            ReadingPage { layout in
                VStack(alignment: .leading, spacing: Space.section) {
                    if let reason = shelf.workspace.readOnlyReason {
                        Label(reason, systemImage: "exclamationmark.triangle")
                    }
                    ShelfPanels(panels: panels, layout: layout) { shelf.open($0.id, $1) }
                }
            }
            .id(shelf.session.scenarioID + panels.map(\.id).joined(separator: "/"))
            .navigationTitle(shelf.canGoBack ? (panels.first?.sidebarTitle ?? "首页") : "首页")
        }
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        if shelf.canGoBack {
            ToolbarItem(placement: .navigation) {
                Button("返回", systemImage: "chevron.backward") { shelf.back() }
                    .help("返回（⌘[）")
                    .accessibilityIdentifier("shelf.back")
            }
        }
        ToolbarItem(placement: .primaryAction) {
            let scenes = shelf.session.library.scenarios
            let scenario = scenes.first(where: { $0.id == shelf.session.scenarioID })?.label ?? "内置场景"
            Menu {
                Picker("内置场景", selection: Binding(get: { shelf.session.scenarioID }, set: shelf.choose)) {
                    ForEach(scenes) { Text($0.label).tag($0.id) }
                }.pickerStyle(.inline)
            } label: {
                Label(scenario, systemImage: "square.stack.3d.up")
            }
            .help("切换场景，当前为\(scenario)")
            .accessibilityLabel("切换场景")
            .accessibilityValue(Text(scenario))
            .accessibilityIdentifier("shelf.scenarios")
        }
        #if compiler(>=6.2)
        if #available(macOS 26.0, *), !opaque {
            ToolbarItem(placement: .primaryAction) {
                editButton.buttonStyle(.glass)
            }
            .sharedBackgroundVisibility(.hidden)
        } else {
            ToolbarItem(placement: .primaryAction) { editButton.buttonStyle(.bordered) }
        }
        #else
        ToolbarItem(placement: .primaryAction) { editButton.buttonStyle(.bordered) }
        #endif
    }

    private var editButton: some View {
        Button("编辑布局", systemImage: "slider.horizontal.3") { shelf.edit() }
            .labelStyle(.titleAndIcon)
            .help("编辑首页布局（⇧⌘L）")
            .disabled(!shelf.canEdit)
            .accessibilityIdentifier("shelf.edit")
    }
}
#endif
