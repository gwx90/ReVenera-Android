import SwiftUI

@main
struct ReVeneraApp: App {
    @StateObject private var library = ReaderLibrary()

    var body: some Scene {
        WindowGroup(id: "home") {
            Group {
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("-homeSamples") {
                    HomeWindow()
                } else {
                    ReaderWindow(demo: library.isDemo).environmentObject(library)
                }
                #else
                ReaderWindow(demo: false).environmentObject(library)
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
