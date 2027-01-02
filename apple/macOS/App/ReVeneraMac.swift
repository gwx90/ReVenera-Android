import SwiftUI

@main
struct ReVeneraMac: App {
    private let library: ReaderLibrary
    private let layout: PersonalLayout
    private let defaults: UserDefaults
    #if DEBUG
    private var samples: MacWorkspace?
    #endif

    init() {
        SavedAlerts.shared.configure()
        #if DEBUG
        if MacReview.enabled || CommandLine.arguments.contains("-homeSamples") {
            guard let url = Bundle.main.url(forResource: "HomeSamples", withExtension: nil),
                  let fixtures = try? HomeLibrary(directory: url),
                  let workspace = try? MacWorkspace(library: fixtures, file: nil) else {
                MacReview.emit("FAIL loading samples")
                exit(1)
            }
            samples = workspace
            if MacReview.enabled { MacReview.start() }
        }
        if ReaderReview.enabled { ReaderReview.start() }
        if ReaderReview.enabled || samples != nil || CommandLine.arguments.contains("-navigationDemo") {
            defaults = ReaderReview.defaults
            library = ReaderLibrary(directory: ReaderReview.directory, defaults: defaults)
            layout = PersonalLayout(file: nil)
            return
        }
        #endif
        defaults = .standard
        library = ReaderLibrary()
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
        layout = PersonalLayout(file: support?.appendingPathComponent("ReVenera/ReaderLayout.json"))
    }

    var body: some Scene {
        WindowGroup("ReVenera", id: "shelf") {
            #if DEBUG
            if let samples {
                ShelfView(workspace: samples).environment(\.locale, Locale(identifier: "zh-Hans"))
            } else if ReaderReview.enabled {
                // Build the SwiftUI accessibility tree for this test window even
                // when no assistive technology is running on the host Mac.
                reader.environment(\.accessibilityEnabled, true)
            } else {
                reader
            }
            #else
            reader
            #endif
        }
        .defaultSize(width: 1104, height: 800)
        .commands {
            SidebarCommands()
            ShelfCommands()
        }
        Settings {
            MacSettings(layout: layout, library: library).modifier(ProtectedWindow())
        }
    }

    private var reader: some View {
        ReaderShelf(library: library, layout: layout, defaults: defaults).modifier(SavedSession(local: library)).modifier(ProtectedWindow())
    }
}

private struct CurrentShelf: FocusedValueKey { typealias Value = ShelfWindow }
private struct CurrentReader: FocusedValueKey { typealias Value = MacReader }

extension FocusedValues {
    var shelf: ShelfWindow? {
        get { self[CurrentShelf.self] }
        set { self[CurrentShelf.self] = newValue }
    }
    var reader: MacReader? {
        get { self[CurrentReader.self] }
        set { self[CurrentReader.self] = newValue }
    }
}

struct ShelfCommands: Commands {
    @FocusedValue(\.shelf) private var shelf
    @FocusedValue(\.reader) private var reader
    private var editor: (any LayoutEditing)? {
        if let reader { return reader.editor }
        return shelf
    }

    var body: some Commands {
        CommandGroup(after: .newItem) {
            Button("打开漫画…") { reader?.importBook() }
                .keyboardShortcut("o")
                .disabled(reader == nil || editor?.busy != false)
            Button("导入图片文件夹…") { reader?.importFolder() }
                .keyboardShortcut("o", modifiers: [.command, .shift])
                .disabled(reader == nil || editor?.busy != false)
            Divider()
            Button("导入首页布局…") { editor?.importLayout() }
                .keyboardShortcut("i")
                .disabled(editor?.canEdit != true)
            Button("导出首页布局…") { editor?.exportLayout() }
                .keyboardShortcut("e", modifiers: [.command, .shift])
                .disabled(editor?.busy != false)
        }
        CommandMenu("书架") {
            Button("返回") {
                if let reader { reader.back() } else { shelf?.back() }
            }
            .keyboardShortcut("[")
            .disabled(editor?.busy != false || (reader?.canGoBack ?? shelf?.canGoBack) != true)
            Button("首页") {
                if let reader { reader.select(.home) } else { shelf?.select(.home) }
            }
            .keyboardShortcut("1")
            .disabled(editor?.busy != false)
            Button("继续阅读") {
                if let reader, let book = reader.library.recent.first { reader.read(book) }
                else { shelf?.resume() }
            }
            .keyboardShortcut(.return, modifiers: .command)
            .disabled(editor?.busy != false || (reader?.library.recent.first == nil && shelf?.resumeTarget == nil))
            Divider()
            Button("编辑首页布局…") { editor?.edit() }
                .keyboardShortcut("l", modifiers: [.command, .shift])
                .disabled(editor?.canEdit != true)
        }
    }
}

private struct MacSettings: View {
    let layout: PersonalLayout
    @ObservedObject var library: ReaderLibrary
    @State private var editing: PersonalEditor?
    var body: some View {
        NavigationStack {
            Form {
            Section("首页") {
                ForEach(layout.store.current.modules.slots) { slot in
                    LabeledContent {
                        Text(LocalizedStringKey(slot.enabled ? "显示" : "已隐藏"))
                    } label: { slot.heading }
                }
                Button("管理模块…") {
                    let editor = PersonalEditor(layout)
                    editor.edit()
                    editing = editor
                }.disabled(layout.warning != nil)
                Text("在书架窗口按 ⇧⌘L 调整模块顺序和可见性。").foregroundStyle(.secondary)
            }
            Section("本地书库") {
                LabeledContent("已导入的漫画", value: "\(library.visible.count) 本")
                Text("打开漫画会在本机保存副本。可在备份与同步中交换收藏、历史与页码。")
                    .foregroundStyle(.secondary)
            }
            Section("收藏") { FavoriteSettings() }
            PreferenceLinks(library: library)
            }
            .formStyle(.grouped)
        }
        .frame(width: 560, height: 580)
        .sheet(isPresented: Binding(get: { editing?.draft != nil }, set: { if !$0 { editing = nil } })) {
            if let editing { LayoutEditor(shelf: editing, names: PersonalLayout.names) }
        }
    }
}
