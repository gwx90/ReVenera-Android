import SwiftUI
import UserNotifications
import CryptoKit

/// A notification identifies exactly one source and book. Keep script IDs,
/// including signed URLs, out of notification payloads and scene restoration.
@MainActor
final class SavedAlerts: NSObject, ObservableObject, UNUserNotificationCenterDelegate {
    static let shared = SavedAlerts()
    @Published private(set) var pending: String?
    @Published private(set) var denied = false
    @Published private(set) var enabled = UserDefaults.standard.bool(forKey: "saved.alerts")
    private var checked: Date?

    private func identifier(_ book: BrowseBook) -> String {
        let key = Data("\(book.key.utf8.count):\(book.key)\(book.id)".utf8)
        return "update." + Data(SHA256.hash(data: key)).base64EncodedString()
    }

    func configure() {
        UNUserNotificationCenter.current().delegate = self
    }

    func request(_ active: Bool) {
        guard active else {
            enabled = false
            UserDefaults.standard.set(false, forKey: "saved.alerts")
            return
        }
        Task {
            let allowed = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert])
            enabled = allowed == true
            denied = !enabled
            UserDefaults.standard.set(enabled, forKey: "saved.alerts")
            if enabled { foreground() }
        }
    }

    func foreground() {
        guard enabled, let favorites = SavedStore.shared.value?.favorites,
              favorites.contains(where: { $0.following }), !SavedStore.shared.checking,
              checked.map({ Date().timeIntervalSince($0) >= 3600 }) ?? true else { return }
        checked = Date()
        SavedStore.shared.checkUpdates()
    }

    func notify(new items: [SavedFavorite], previous: [SavedFavorite]) {
        guard enabled else { return }
        for item in items where !previous.contains(where: {
            $0.book.identity == item.book.identity && $0.latest == item.latest
        }) {
            let content = UNMutableNotificationContent()
            content.title = item.book.title
            content.body = item.latest.isEmpty ? "关注的漫画有更新" : item.latest
            let request = UNNotificationRequest(identifier: identifier(item.book), content: content, trigger: nil)
            UNUserNotificationCenter.current().add(request) { _ in }
        }
    }

    func consume(_ value: SavedLibrary?) -> BrowseIdentity? {
        guard let pending, let value else { return nil }
        self.pending = nil
        return value.favorites.first { identifier($0.book) == pending }?.book.identity
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            willPresent notification: UNNotification) async
        -> UNNotificationPresentationOptions { [.banner, .list] }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            didReceive response: UNNotificationResponse) async {
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier else { return }
        let id = response.notification.request.identifier
        await MainActor.run { self.pending = id }
    }
}

struct SavedSession: ViewModifier {
    let local: ReaderLibrary
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var store = SavedStore.shared
    @ObservedObject private var alerts = SavedAlerts.shared
    @State private var open: BrowseIdentity?

    func body(content: Content) -> some View {
        content
            .onAppear {
                guard !local.isDemo else { return }
                store.connect(local)
                visit()
            }
            .onChange(of: phase) { next in
                if next == .active { store.active(); visit() }
                if next == .background { store.background() }
            }
            .onChange(of: alerts.pending) { _ in visit() }
            .onChange(of: store.value != nil) { _ in visit() }
            .sheet(isPresented: Binding(get: { open != nil }, set: { if !$0 { open = nil } })) {
                if let open { SourceSheet(title: "追更") { BrowseDetailPage(identity: open) } }
            }
    }

    private func visit() {
        if phase == .active, let target = alerts.consume(store.value) { open = target }
    }
}

struct SavedUpdates: View {
    @ObservedObject private var store = SavedStore.shared
    @ObservedObject private var sources = SourceStore.shared
    @ObservedObject private var alerts = SavedAlerts.shared

    var body: some View {
        List {
            SavedStatus()
            Section {
                if store.checking { ProgressView("正在检查更新") }
                else {
                    Button(action: store.checkUpdates) {
                        Label("检查更新", systemImage: "arrow.clockwise")
                    }.disabled(store.value == nil).accessibilityIdentifier("updates.check")
                }
                if let count = store.failures {
                    Text(count == 0 ? "检查完成" : "有 \(count) 部未能检查，请确认漫画源和登录状态。")
                        .font(ReadingFont.metadata).foregroundStyle(.secondary)
                }
                Toggle("更新通知", isOn: Binding(get: { alerts.enabled }, set: alerts.request))
                if alerts.denied { Text("未获通知权限，仍可手动检查。").foregroundStyle(.secondary) }
            } footer: {
                Text("开启通知后，进入应用时会检查关注的作品，每小时最多自动检查一次。")
            }
            if let library = store.value {
                Section("有更新") {
                    if library.updates.isEmpty { Text("暂无更新").foregroundStyle(.secondary) }
                    ForEach(library.updates, id: \.book.identity) { item in
                        update(item)
                    }
                }
                Section("关注中的漫画") {
                    let following = library.inFolder("").filter { $0.following && !$0.updated }
                    if following.isEmpty && library.updates.isEmpty {
                        Text("收藏在线漫画后，可在这里查看连载更新。").foregroundStyle(.secondary)
                    }
                    ForEach(following, id: \.book.identity) { item in update(item) }
                }
            }
        }
    }

    private func update(_ item: SavedFavorite) -> some View {
        NavigationLink {
            BrowseDetailPage(identity: item.book.identity)
        } label: {
            VStack(alignment: .leading, spacing: Space.tight) {
                Text(item.book.title).font(ReadingFont.title)
                Text([sources.state?.item(item.book.key)?.name ?? item.book.key, item.latest]
                    .filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(ReadingFont.metadata).foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("updates.book." + item.book.key + "." + item.book.id)
        .contextMenu {
            Button("取消追更") {
                store.send(SourceRequest(op: "follow", key: item.book.key, id: item.book.id, enabled: false))
            }
        }
    }
}
