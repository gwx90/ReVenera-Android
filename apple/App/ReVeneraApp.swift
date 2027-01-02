import SwiftUI
#if DEBUG && targetEnvironment(simulator)
import Combine
#endif

@main
struct ReVeneraApp: App {
    @StateObject private var library = makeLibrary()

    init() { SavedAlerts.shared.configure() }

    @MainActor private static func makeLibrary() -> ReaderLibrary {
        #if DEBUG && targetEnvironment(simulator)
        if let key = ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_TEST"],
           let id = UUID(uuidString: key) {
            let suite = "ArchiveReview-" + id.uuidString
            let directory = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
            if let encoded = ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_DATA"],
               let data = Data(base64Encoded: encoded) {
                try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try? data.write(to: directory.appendingPathComponent("分卷.cbz"), options: .atomic)
            }
            let library = ReaderLibrary(directory: directory, defaults: UserDefaults(suiteName: suite)!)
            // Only seed the isolated simulator profile on its first launch.
            // The relaunch test must use the actual persisted layout and grants.
            if CommandLine.arguments.contains("-homeSourceReview"), CommandLine.arguments.contains("-browseReview") {
                Task { @MainActor in
                    for await state in SourceStore.shared.$state.values {
                        guard let state else { continue }
                        var daily = LocalModule(.sourceDaily)
                        daily.style = .list
                        daily.chooseSource("f5_a", period: nil)
                        daily.includeSource("b2_other", enabled: true)
                        daily.tagInput = "风"
                        guard let selection = HomeSourceSelection(slot: daily, state: state) else { return }
                        selection.approve(&daily)
                        library.modules(LocalLayout([daily]))
                        return
                    }
                }
            }
            return library
        }
        if let key = ProcessInfo.processInfo.environment["REVENERA_PDF_TEST"],
           let id = UUID(uuidString: key) {
            // An isolated two-page document survives the app restart in the UI test.
            let suite = "PDFReview-" + id.uuidString
            let directory = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
            let url = directory.appendingPathComponent("云端.pdf")
            if !FileManager.default.fileExists(atPath: url.path) {
                try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                let bounds = CGRect(x: 0, y: 0, width: 360, height: 480)
                try? UIGraphicsPDFRenderer(bounds: bounds).writePDF(to: url) { context in
                    for (index, color) in [UIColor.systemIndigo, UIColor.systemTeal].enumerated() {
                        context.beginPage()
                        color.setFill()
                        context.fill(bounds)
                        ("云端 · 第 \(index + 1) 页" as NSString).draw(at: CGPoint(x: 48, y: 200),
                            withAttributes: [.font: UIFont.boldSystemFont(ofSize: 32), .foregroundColor: UIColor.white])
                    }
                }
            }
            return ReaderLibrary(directory: directory, defaults: UserDefaults(suiteName: suite)!)
        }
        #endif
        return ReaderLibrary()
    }

    var body: some Scene {
        WindowGroup(id: "home") {
            Group {
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("-homeSamples") {
                    HomeWindow().environment(\.locale, Locale(identifier: "zh-Hans"))
                } else {
                    ReaderWindow(demo: library.isDemo).environmentObject(library).modifier(SavedSession(local: library)).modifier(ProtectedWindow())
                }
                #else
                ReaderWindow(demo: false).environmentObject(library).modifier(SavedSession(local: library)).modifier(ProtectedWindow())
                #endif
            }
                #if DEBUG
                .preferredColorScheme(ProcessInfo.processInfo.arguments.contains("-reviewDark") ? .dark : nil)
                #endif
        }
    }
}

#if DEBUG
private struct HomeWindow: View {
    @Environment(\.readingReducedMotion) private var reduceMotion
    @SceneStorage("revenera.home.location.v1") private var saved: Data?
    @State private var session: HomeSession?
    @State private var unavailable = false

    var body: some View {
        Group {
            if let binding = Binding($session) {
                HomeView(session: binding)
            } else if unavailable {
                ReadingPage { _ in
                    VStack(alignment: .leading, spacing: Space.item) {
                        Label("无法打开内置样例", systemImage: "exclamationmark.triangle")
                            .font(ReadingFont.heading)
                            .accessibilityAddTraits(.isHeader)
                        Text("请重新准备样例资源并构建应用。").font(ReadingFont.body)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(Space.inset)
                    .readingSurface()
                }
            } else {
                ProgressView("正在整理书架")
                    .font(ReadingFont.body)
                    .padding(Space.inset)
                    .task { load() }
            }
        }
        .transaction { transaction in
            if reduceMotion { transaction.disablesAnimations = true }
        }
        .onChange(of: session?.location) { location in
            if let location { saved = try? JSONEncoder().encode(location) }
        }
    }

    private func load() {
        do {
            guard let url = Bundle.main.url(forResource: "HomeSamples", withExtension: nil)
            else { throw HomeError.invalidSample }
            let fresh = ProcessInfo.processInfo.arguments.contains("-freshScene")
            session = try HomeSession(library: HomeLibrary(directory: url), restoring: fresh ? nil : saved)
        } catch {
            unavailable = true
        }
    }
}
#endif
