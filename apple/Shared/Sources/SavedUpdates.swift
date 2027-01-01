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
    @Published private(set) var enabled = false
    @Published private(set) var automatic = false
    private var checked: Date?
    private var configured = false

    private func identifier(_ book: BrowseBook) -> String {
        let key = Data("\(book.key.utf8.count):\(book.key)\(book.id)".utf8)
        return "update." + Data(SHA256.hash(data: key)).base64EncodedString()
    }

    func configure() {
        guard !configured else { return }
        configured = true
        #if DEBUG && os(macOS)
        if ReaderReview.enabled || MacReview.enabled { return }
        #elseif DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_TEST"] != nil { return }
        #endif
        enabled = UserDefaults.standard.bool(forKey: "saved.alerts")
        automatic = UserDefaults.standard.bool(forKey: "saved.autoCheck")
        checked = UserDefaults.standard.object(forKey: "saved.checked") as? Date
        UNUserNotificationCenter.current().delegate = self
    }

    func setAutomatic(_ active: Bool) {
        automatic = active
        UserDefaults.standard.set(active, forKey: "saved.autoCheck")
        if active { foreground() }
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
        }
    }

    func foreground() {
        let store = SavedStore.shared
        guard automatic, let library = store.value,
              !library.following(in: store.followFolder).isEmpty, !store.checking,
              checked.map({ Date().timeIntervalSince($0) >= 3600 }) ?? true else { return }
        checked = Date()
        UserDefaults.standard.set(checked, forKey: "saved.checked")
        store.checkUpdates()
    }

    func notify(new items: [SavedFavorite], previous: [SavedFavorite]) {
        guard enabled else { return }
        for item in items where !previous.contains(where: {
            $0.book.identity == item.book.identity && $0.latest == item.latest
        }) {
            let content = UNMutableNotificationContent()
            let hide = AppProtection.shared.enabled || AppProtection.shared.conceal
            content.title = hide ? "ReVenera" : item.book.title
            content.body = hide || item.latest.isEmpty ? PreferenceCenter.shared.systemMessage("关注的漫画有更新") : item.latest
            let request = UNNotificationRequest(identifier: identifier(item.book), content: content, trigger: nil)
            UNUserNotificationCenter.current().add(request) { _ in }
        }
    }

    func consume(_ value: SavedLibrary?) -> BrowseIdentity? {
        guard let pending, let value else { return nil }
        self.pending = nil
        return value.updates.first { identifier($0.book) == pending }?.book.identity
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
            .task(id: alerts.automatic) {
                guard alerts.automatic, !local.isDemo else { return }
                while !Task.isCancelled {
                    do { try await Task.sleep(for: .seconds(3600)) } catch { return }
                    alerts.foreground()
                }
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

struct FollowFolderPicker: View {
    let folders: [String]
    @ObservedObject private var store = SavedStore.shared

    var body: some View {
        Picker("追更收藏夹", selection: Binding(get: { store.followFolder }, set: store.follow)) {
            Text("全部收藏").tag("")
            ForEach(folders, id: \.self) { Text($0).tag($0) }
        }.pickerStyle(.menu).disabled(store.checking)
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
                Toggle("自动检查更新", isOn: Binding(get: { alerts.automatic }, set: alerts.setAutomatic))
                Toggle("更新通知", isOn: Binding(get: { alerts.enabled }, set: alerts.request))
                if alerts.denied { Text("未获通知权限，仍可手动检查。").foregroundStyle(.secondary) }
            } footer: {
                Text("开启自动检查后，应用运行时每小时最多检查一次。通知会显示书名和最新章节。")
            }
            if let library = store.value {
                let folder = store.followFolder
                let books = library.following(in: folder)
                let updates = books.filter { $0.updated }
                if library.folders.count > 1 { FollowFolderPicker(folders: library.folders) }
                Section("有更新") {
                    if updates.isEmpty { Text("暂无更新").foregroundStyle(.secondary) }
                    else {
                        Button("全部标为已读（\(updates.count)）") {
                            store.send(SourceRequest(op: "markRead", folder: folder))
                        }
                    }
                    ForEach(updates, id: \.book.identity) { item in
                        update(item)
                    }
                }
                Section("关注中的漫画") {
                    let following = books.filter { !$0.updated }
                    if books.isEmpty {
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
            if item.updated {
                Button("标为已读") { store.send(SourceRequest(op: "markRead", key: item.book.key, id: item.book.id)) }
            }
            Button("取消追更") {
                store.send(SourceRequest(op: "follow", key: item.book.key, id: item.book.id, enabled: false))
            }
        }
    }
}
