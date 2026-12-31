import SwiftUI

@main
struct ReVeneraApp: App {
    var body: some Scene {
        WindowGroup {
            HomeWindow()
                .tint(.indigo)
        }
    }
}

private struct HomeWindow: View {
    @SceneStorage("revenera.home.location.v1") private var saved: Data?
    @State private var session: HomeSession?
    @State private var unavailable = false

    var body: some View {
        Group {
            if let binding = Binding($session) {
                HomeView(session: binding)
            } else if unavailable {
                Label("无法打开内置样例，请重新构建应用。", systemImage: "exclamationmark.triangle")
                    .padding()
            } else {
                ProgressView("正在整理书架")
                    .task { load() }
            }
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
