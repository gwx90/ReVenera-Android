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
    let target: ShelfCommandTarget
    @SceneStorage("revenera.mac.window.v1") private var location: Data?
    @State private var restored = false
    @Environment(\.opaqueControls) private var opaque
    @Environment(\.readingReducedMotion) private var reducedMotion
    @Environment(\.openWindow) private var openWindow

    init(workspace: MacWorkspace, target: ShelfCommandTarget) {
        self.target = target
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
        .background {
            ShelfWindowLink { window in
                if window.isKeyWindow { target.current = shelf }
                #if DEBUG
                if MacReview.enabled {
                    MacReview.emit("STEP key route \(target.current === shelf)")
                    MacReview.attach(window, shelf) { openWindow(id: "shelf") }
                }
                #endif
            } release: {
                if target.current === shelf { target.current = nil }
            }
        }
        .onChange(of: [shelf.canGoBack, shelf.canEdit, shelf.busy, shelf.resumeTarget != nil]) { _, _ in
            if target.current === shelf { target.objectWillChange.send() }
        }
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
            LayoutEditor(shelf: shelf)
        }
        .alert("无法完成操作", isPresented: Binding(
            get: { shelf.problem != nil }, set: { if !$0 { shelf.problem = nil } }
        )) {
            Button("好", role: .cancel) { shelf.problem = nil }
        } message: { Text(shelf.problem ?? "") }
        .transaction { if reducedMotion { $0.disablesAnimations = true } }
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

private struct ShelfWindowLink: NSViewRepresentable {
    let connect: (NSWindow) -> Void
    let release: () -> Void

    final class Link: NSView {
        var connect: ((NSWindow) -> Void)?
        var releaseTarget: (() -> Void)?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            let center = NotificationCenter.default
            center.removeObserver(self)
            guard let window else {
                DispatchQueue.main.async { self.releaseTarget?() }
                return
            }
            center.addObserver(self, selector: #selector(activate), name: NSWindow.didBecomeKeyNotification, object: window)
            center.addObserver(self, selector: #selector(releaseCommand), name: NSWindow.didResignKeyNotification, object: window)
            DispatchQueue.main.async { self.activate() }
        }

        @objc func activate() { if let window { connect?(window) } }
        @objc func releaseCommand() { releaseTarget?() }
    }

    func makeNSView(context: Context) -> Link {
        let view = Link()
        view.connect = connect
        view.releaseTarget = release
        return view
    }
    func updateNSView(_ view: Link, context: Context) {
        view.connect = connect
        view.releaseTarget = release
    }
}
