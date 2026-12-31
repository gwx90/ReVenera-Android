#if DEBUG
import AppKit
import ScreenCaptureKit
import SwiftUI

/// Inspect this process's own windows. Never request desktop or other apps' content.
@MainActor
enum MacReview {
    static let enabled = CommandLine.arguments.contains("-reviewMac")
    private static var windows: [(NSWindow, ShelfWindow)] = []
    private static var activity: NSObjectProtocol?

    static func start() {
        emit("STEP startup")
        activity = ProcessInfo.processInfo.beginActivity(options: .userInitiatedAllowingIdleSystemSleep,
                                                        reason: "Review ReVenera windows")
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
            guard windows.isEmpty else { return }
            emit("STEP launch \(NSApp.isActive) \(NSApp.windows.filter(\.isVisible).count) visible")
            if !NSApp.windows.contains(where: { $0.isVisible && $0.canBecomeMain }),
               let newWindow = NSApp.mainMenu?.items.flatMap({ $0.submenu?.items ?? [] })
                .first(where: { $0.keyEquivalent == "n" && $0.keyEquivalentModifierMask == .command }),
               let menu = newWindow.menu {
                menu.performActionForItem(at: menu.index(of: newWindow))
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 15) {
            guard windows.isEmpty else { return }
            emit("FAIL no ReVenera window in this login session")
            exit(1)
        }
    }

    private struct Failure: Error {
        let reason: String
        init(_ reason: String) { self.reason = reason }
    }

    static func attach(_ window: NSWindow, _ shelf: ShelfWindow, _ open: @escaping () -> Void) {
        guard enabled, !windows.contains(where: { $0.0 === window }) else { return }
        windows.append((window, shelf))
        emit("STEP window \(windows.count)")
        guard windows.count == 1 else { return }
        Task {
            do {
                try await check(window, shelf, open)
                emit("PASS macOS")
                exit(0)
            } catch {
                emit("FAIL " + ((error as? Failure)?.reason ?? "AppKit review failed"))
                exit(1)
            }
        }
    }

    static func emit(_ line: String) {
        FileHandle.standardOutput.write(Data((line + "\n").utf8))
    }

    private static func settle() async throws {
        try await Task.sleep(for: .milliseconds(650))
    }

    private static func capture(_ name: String, _ window: NSWindow) async throws {
        emit("STEP capture \(name)")
        try await settle()
        window.contentView?.layoutSubtreeIfNeeded()
        window.displayIfNeeded()
        guard #available(macOS 14.4, *) else { throw Failure("Window review requires macOS 14.4") }
        let ours = try await SCShareableContent.currentProcess
        guard let source = ours.windows.first(where: { $0.windowID == CGWindowID(window.windowNumber) })
        else { throw Failure("Window is not visible for \(name)") }
        let filter = SCContentFilter(desktopIndependentWindow: source)
        let configuration = SCStreamConfiguration()
        configuration.showsCursor = false
        configuration.ignoreShadowsSingleWindow = true
        configuration.width = Int(source.frame.width * window.backingScaleFactor)
        configuration.height = Int(source.frame.height * window.backingScaleFactor)
        let image = try await SCScreenshotManager.captureImage(contentFilter: filter, configuration: configuration)
        let bitmap = NSBitmapImageRep(cgImage: image)
        guard let data = bitmap.representation(using: .png, properties: [:]) else {
            throw Failure("PNG export failed for \(name)")
        }
        emit("IMAGE \(name) \(data.base64EncodedString())")
    }

    /// Route the shortcut through the app menu, never through the system event queue.
    private static func shortcut(_ key: String, code: UInt16, in window: NSWindow) async throws {
        NSApp.mainMenu?.update()
        let menu = NSApp.mainMenu?.items.first(where: { $0.title == "书架" })?.submenu
        menu?.update()
        for item in menu?.items ?? [] where !item.isSeparatorItem {
            emit("STEP shortcut \(item.keyEquivalent.utf8.first ?? 0) enabled \(item.isEnabled) keyWindow \(window.isKeyWindow)")
        }
        guard let event = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: [.command],
            timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil,
            characters: key, charactersIgnoringModifiers: key, isARepeat: false, keyCode: code),
              menu?.performKeyEquivalent(with: event) == true else {
            throw Failure("Menu shortcut \(code) not handled")
        }
        try await settle()
    }

    private static func check(_ window: NSWindow, _ shelf: ShelfWindow, _ open: () -> Void) async throws {
        window.appearance = NSAppearance(named: .aqua)
        window.setContentSize(NSSize(width: 1104, height: 800))
        NSApp.activate()
        window.makeKeyAndOrderFront(nil)
        try await settle()
        try await capture("Home", window)
        guard shelf.charts.count == 8 else { throw Failure("Missing charts") }
        try await shortcut("\r", code: 36, in: window)
        guard shelf.destination?.command.page == 38 else { throw Failure("Resume command") }
        try await capture("Resume", window)
        try await shortcut("[", code: 33, in: window)
        guard shelf.destination == nil else { throw Failure("Back command") }

        shelf.choose("same-id")
        shelf.select(.book("source_b/42"))
        guard shelf.destination?.book.title == "山间来信" else { throw Failure("Source selection") }
        window.appearance = NSAppearance(named: .darkAqua)
        try await capture("Details", window)
        window.setContentSize(NSSize(width: 640, height: 620))
        try await capture("Narrow", window)
        guard window.frame.width < 760, shelf.selection == .book("source_b/42") else {
            throw Failure("Resize lost selection")
        }
        shelf.choose("denied")
        try await capture("Denied", window)
        shelf.choose("home")
        window.setContentSize(NSSize(width: 1104, height: 800))
        try await capture("HomeDark", window)

        open()
        for _ in 0..<20 where windows.count < 2 { try await settle() }
        guard windows.count == 2 else { throw Failure("Second window did not open") }
        let (second, other) = windows[1]
        second.makeKeyAndOrderFront(nil)
        try await settle()
        try await shortcut("\r", code: 36, in: second)
        guard other.destination?.command.episode == 12, shelf.destination == nil else {
            throw Failure("Menu affected the wrong window")
        }
        shelf.edit()
        other.edit()
        try await settle()
        guard let editor = second.attachedSheet else { throw Failure("Missing layout sheet") }
        try await capture("Editor", editor)
        shelf.draft?.move("local.weekly_b", by: -2)
        other.draft?.setHidden(true, for: "local.read")
        shelf.save()
        guard other.isStale else { throw Failure("Stale draft not detected") }
        other.save()
        guard other.draft != nil, other.workspace.layout.current.hidden.isEmpty else {
            throw Failure("Stale draft overwrote layout")
        }
        try await capture("Conflict", editor)
        other.reload()
        guard other.draft == shelf.workspace.layout.current else { throw Failure("Reload failed") }
        other.draft = nil
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".json")
        defer { try? FileManager.default.removeItem(at: file) }
        try shelf.workspace.layout.current.encoded().write(to: file, options: .atomic)
        try other.preview(MacLayoutStore.readDocument(file))
        guard other.draft == shelf.workspace.layout.current else { throw Failure("Layout round trip failed") }
    }
}
#endif
