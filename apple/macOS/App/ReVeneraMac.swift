import SwiftUI

@main
struct ReVeneraMac: App {
    private let workspace: MacWorkspace?

    init() {
        #if DEBUG
        if MacReview.enabled { MacReview.start() }
        #endif
        do {
            guard let url = Bundle.main.url(forResource: "HomeSamples", withExtension: nil)
            else { throw HomeError.invalidSample }
            let library = try HomeLibrary(directory: url)
            let support = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                      appropriateFor: nil, create: true)
            var file: URL? = support.appendingPathComponent("ReVenera/HomeLayout.json")
            #if DEBUG
            if MacReview.enabled { file = nil }
            #endif
            workspace = try MacWorkspace(library: library, file: file)
            #if DEBUG
            if MacReview.enabled { MacReview.emit("STEP samples") }
            #endif
        } catch {
            #if DEBUG
            if MacReview.enabled {
                MacReview.emit("FAIL loading samples")
                exit(1)
            }
            #endif
            workspace = nil
        }
    }

    var body: some Scene {
        if #available(macOS 15.0, *) {
            shelfGroup.defaultLaunchBehavior(.presented)
        } else {
            shelfGroup
        }
    }

    private var shelfGroup: some Scene {
        WindowGroup("ReVenera", id: "shelf") {
            if let workspace {
                ShelfView(workspace: workspace)
            } else {
                ContentUnavailableView("无法打开内置样例", systemImage: "books.vertical",
                    description: Text("请重新准备 HomeSamples 并构建应用。"))
            }
        }
        .defaultSize(width: 1104, height: 800)
        .commands {
            SidebarCommands()
            ShelfCommands()
        }
    }
}

private struct CurrentShelf: FocusedValueKey {
    typealias Value = ShelfWindow
}

extension FocusedValues {
    var shelf: ShelfWindow? {
        get { self[CurrentShelf.self] }
        set { self[CurrentShelf.self] = newValue }
    }
}

struct ShelfCommands: Commands {
    @FocusedValue(\.shelf) private var shelf

    var body: some Commands {
        CommandGroup(after: .newItem) {
            Button("导入首页布局…") { shelf?.importLayout() }
                .keyboardShortcut("o")
                .disabled(shelf?.canEdit != true)
            Button("导出首页布局…") { shelf?.exportLayout() }
                .keyboardShortcut("e", modifiers: [.command, .shift])
                .disabled(shelf?.busy != false)
        }
        CommandMenu("书架") {
            Button("返回") { shelf?.back() }
                .keyboardShortcut("[")
                .disabled(shelf?.busy != false || shelf?.canGoBack != true)
            Button("首页") { shelf?.select(.home) }
                .keyboardShortcut("1")
                .disabled(shelf?.busy != false)
            Button("继续阅读") {
                shelf?.resume()
                #if DEBUG
                if MacReview.enabled { MacReview.emit("STEP resume \(shelf?.destination?.command.page ?? -1)") }
                #endif
            }
                .keyboardShortcut(.return, modifiers: .command)
                .disabled(shelf?.busy != false || shelf?.resumeTarget == nil)
            Divider()
            Button("编辑首页布局…") { shelf?.edit() }
                .keyboardShortcut("l", modifiers: [.command, .shift])
                .disabled(shelf?.canEdit != true)
        }
    }
}
