import SwiftUI
import LocalAuthentication
#if os(iOS)
import UIKit
#else
import AppKit
#endif

@MainActor
final class AppProtection: ObservableObject {
    static let shared = AppProtection()
    private let defaults = PreferenceCenter.shared.defaults
    @Published private(set) var enabled = false
    @Published private(set) var locked = false
    @Published private(set) var busy = false
    @Published private(set) var problem = false
    @Published var conceal = false {
        didSet { defaults.set(conceal, forKey: "privacy.conceal") }
    }
    private var context: LAContext?

    private init() {
        enabled = defaults.bool(forKey: "privacy.enabled")
        #if DEBUG && targetEnvironment(simulator)
        if CommandLine.arguments.contains("-reviewLocked"),
           ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_TEST"].flatMap(UUID.init(uuidString:)) != nil {
            enabled = true
        }
        #endif
        locked = enabled
        conceal = defaults.bool(forKey: "privacy.conceal")
    }

    func authenticate(enable: Bool) {
        guard !busy else { return }
        let attempt = LAContext()
        guard attempt.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else { problem = true; return }
        context = attempt
        problem = false
        busy = true
        Task {
            let reason = PreferenceCenter.shared.systemMessage(enable ? "验证身份以访问 ReVenera 书库" : "验证身份以关闭应用锁")
            let accepted = try? await attempt.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)
            guard context === attempt else { return }
            busy = false
            context = nil
            guard accepted == true else { problem = true; return }
            enabled = enable
            defaults.set(enable, forKey: "privacy.enabled")
            locked = false
        }
    }

    func lock() {
        context?.invalidate()
        context = nil
        busy = false
        problem = false
        locked = enabled
    }

    #if os(iOS)
    // Cover the actual app windows, including sheets and full-screen readers,
    // synchronously before UIKit captures the app-switcher snapshot.
    private var covers = [ObjectIdentifier: UIView]()
    func shield(_ scene: UIWindowScene) {
        guard enabled || conceal else { return }
        for window in scene.windows where !window.isHidden && window.windowLevel == .normal {
            let key = ObjectIdentifier(window)
            guard covers[key] == nil else { continue }
            let cover = UIView(frame: window.bounds)
            cover.backgroundColor = .systemBackground
            cover.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            cover.accessibilityViewIsModal = true
            window.addSubview(cover)
            covers[key] = cover
        }
    }

    func reveal(_ scene: UIWindowScene) {
        for window in scene.windows { covers.removeValue(forKey: ObjectIdentifier(window))?.removeFromSuperview() }
    }
    #else
    // A SwiftUI overlay on the parent window cannot cover an AppKit sheet.
    // Shield both the reader and all visible sheets before switching apps.
    private var covers = [ObjectIdentifier: NSView]()
    func shieldWindows() {
        guard enabled || conceal else { return }
        for window in NSApp.windows where window.isVisible && (window.canBecomeMain || window.isSheet) {
            guard let content = window.contentView, covers[ObjectIdentifier(window)] == nil else { continue }
            let cover = NSView(frame: content.bounds)
            cover.wantsLayer = true
            cover.layer?.backgroundColor = NSColor.windowBackgroundColor.cgColor
            cover.autoresizingMask = [.width, .height]
            content.addSubview(cover, positioned: .above, relativeTo: nil)
            covers[ObjectIdentifier(window)] = cover
        }
    }

    func revealWindows() {
        for cover in covers.values { cover.removeFromSuperview() }
        covers.removeAll()
    }
    #endif
}

struct PrivacySettings: View {
    @ObservedObject private var privacy = AppProtection.shared
    @ObservedObject private var history = BrowseHistory.shared
    @State private var removing = false

    var body: some View {
        Form {
            Section {
                Toggle("应用锁", isOn: Binding(get: { privacy.enabled }, set: { privacy.authenticate(enable: $0) }))
                    .disabled(privacy.busy).accessibilityIdentifier("privacy.enabled")
                if privacy.enabled { Button("立即锁定") { privacy.lock() } }
                Toggle("隐藏后台内容", isOn: Binding(get: { privacy.enabled || privacy.conceal },
                                                  set: { privacy.conceal = $0 }))
                    .disabled(privacy.enabled)
                if privacy.problem { Text("身份验证未完成，请检查设备密码或生物识别设置。").foregroundStyle(.secondary) }
            } footer: {
                Text("应用锁使用系统身份验证，离开应用时遮蔽书库，返回后需解锁。锁定时更新通知隐藏书名。")
            }
            Section {
                Toggle("私密阅读", isOn: $history.value.privateReading)
                    .accessibilityIdentifier("privacy.reading")
            } footer: {
                Text("不记录本地或在线阅读进度、阅读次数，也不会调整收藏顺序。已有记录会保留。")
            }
            Section {
                Button("清空搜索历史", role: .destructive) { removing = true }.disabled(history.value.searches.isEmpty)
            }
        }.formStyle(.grouped)
        .alert("清空搜索历史？", isPresented: $removing) {
            Button("清空", role: .destructive) { history.value.forget(nil) }
            Button("取消", role: .cancel) {}
        }
    }
}

/// Removing the protected subtree when locked also dismisses presented readers,
/// login sheets and focused commands. No source session starts on a locked launch.
struct ProtectedWindow: ViewModifier {
    @ObservedObject private var privacy = AppProtection.shared
    @ObservedObject private var preferences = PreferenceCenter.shared
    @ObservedObject private var transfer = LibraryTransfer.shared
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        Group {
            if privacy.locked {
                VStack(spacing: Space.inset) {
                    Label("书库已锁定", systemImage: "lock.fill").font(ReadingFont.heading)
                    Button("解锁") { privacy.authenticate(enable: true) }
                        .buttonStyle(.borderedProminent).disabled(privacy.busy)
                        .accessibilityIdentifier("privacy.unlock")
                    if privacy.problem { Text("未通过身份验证，请重试。") }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(ReadingColors.page)
                #if os(macOS)
                .frame(minWidth: 360, minHeight: 300)
                #endif
            } else {
                content.privacySensitive(privacy.enabled || privacy.conceal)
                    .defaultAppStorage(preferences.defaults)
                    .disabled(transfer.applying)
            }
        }
        .environment(\.locale, preferences.locale)
        .preferredColorScheme(preferences.colorScheme)
        .tint(preferences.tint)
        #if os(iOS)
        .onReceive(NotificationCenter.default.publisher(for: UIScene.willDeactivateNotification)) { note in
            if let scene = note.object as? UIWindowScene { privacy.shield(scene) }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIScene.didActivateNotification)) { note in
            if let scene = note.object as? UIWindowScene { privacy.reveal(scene) }
        }
        .onChange(of: phase) { next in
            if next == .background { privacy.lock() }
        }
        #else
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.willResignActiveNotification)) { _ in
            privacy.shieldWindows()
        }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didResignActiveNotification)) { _ in
            if !privacy.busy { privacy.lock() }
        }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            privacy.revealWindows()
        }
        #endif
    }
}
