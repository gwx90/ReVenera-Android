#if DEBUG
import AppKit
import ScreenCaptureKit
import SwiftUI

struct ReviewWindow: NSViewRepresentable {
    let shelf: ShelfWindow
    let openAnother: () -> Void

    func makeNSView(context: Context) -> NSView {
        MacReview.emit("STEP creating window")
        let view = NSView()
        Task { @MainActor in
            for _ in 0..<40 {
                if let window = view.window {
                    MacReview.attach(window, shelf, openAnother)
                    return
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
        return view
    }

    func updateNSView(_ view: NSView, context: Context) {}
}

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
                let issue = error as NSError
                emit("FAIL " + ((error as? Failure)?.reason ?? "AppKit \(issue.domain) \(issue.code)"))
                exit(1)
            }
        }
    }

    static func emit(_ line: String) {
        FileHandle.standardOutput.write(Data((line + "\n").utf8))
    }

    static func settle() async throws {
        try await Task.sleep(for: .milliseconds(650))
    }

    static func capture(_ name: String, _ window: NSWindow) async throws {
        emit("STEP capture \(name)")
        try await settle()
        window.contentView?.layoutSubtreeIfNeeded()
        window.displayIfNeeded()
        if name == "HomeDark", window.effectiveAppearance.bestMatch(from: [.aqua, .darkAqua]) != .darkAqua {
            throw Failure("Window did not adopt the dark appearance")
        }
        guard #available(macOS 14.4, *) else { throw Failure("Window review requires macOS 14.4") }
        let ours = try await SCShareableContent.currentProcess
        guard let source = ours.windows.first(where: { $0.windowID == CGWindowID(window.windowNumber) })
        else { throw Failure("Window is not visible for \(name)") }
        let filter = SCContentFilter(desktopIndependentWindow: source)
        let configuration = SCStreamConfiguration()
        configuration.showsCursor = false
        configuration.ignoreShadowsSingleWindow = true
        configuration.includeChildWindows = true
        configuration.width = Int(source.frame.width * window.backingScaleFactor)
        configuration.height = Int(source.frame.height * window.backingScaleFactor)
        let image = try await SCScreenshotManager.captureImage(contentFilter: filter, configuration: configuration)
        let bitmap = NSBitmapImageRep(cgImage: image)
        guard let data = bitmap.representation(using: .png, properties: [:]) else {
            throw Failure("PNG export failed for \(name)")
        }
        emit("IMAGE \(name) \(data.base64EncodedString())")
    }

    /// Send the shortcut only to this app so the normal command validation runs.
    static func shortcut(_ key: String, code: UInt16, in window: NSWindow, modifiers: NSEvent.ModifierFlags = [.command]) async throws {
        guard let menu = NSApp.mainMenu?.items.first(where: { $0.title == "书架" })?.submenu,
              window.isKeyWindow,
              let event = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: modifiers,
            timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil,
            characters: key, charactersIgnoringModifiers: key, isARepeat: false, keyCode: code) else {
            throw Failure("Menu shortcut \(code) unavailable")
        }
        menu.delegate?.menuNeedsUpdate?(menu)
        menu.update()
        emit("STEP shortcut \(code) enabled \(menu.items.filter(\.isEnabled).count)")
        if code == 31 || code == 34 {
            for item in NSApp.mainMenu?.items ?? [] {
                guard let file = item.submenu, file.items.contains(where: { $0.title == "打开漫画…" }) else { continue }
                file.delegate?.menuNeedsUpdate?(file)
                file.update()
                for action in file.items where action.keyEquivalent.lowercased() == key {
                    emit("STEP file command \(action.title) key \(action.keyEquivalent) mask \(action.keyEquivalentModifierMask.rawValue) enabled \(action.isEnabled)")
                }
            }
        }
        if code == 31 || code == 34 {
            // Exercise AppKit key-equivalent dispatch, independent of the PDF canvas responder.
            let handled = NSApp.mainMenu?.performKeyEquivalent(with: event) ?? false
            emit("STEP file key equivalent \(handled)")
        } else { NSApp.sendEvent(event) }
        try await settle()
    }

    private static func check(_ window: NSWindow, _ shelf: ShelfWindow, _ open: () -> Void) async throws {
        let wide = NSSize(width: 1104, height: 960)
        window.setContentSize(wide)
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
        shelf.reviewDark = true
        try await capture("Details", window)
        window.setContentSize(NSSize(width: 640, height: 620))
        try await capture("Narrow", window)
        guard window.frame.width < 760, shelf.selection == .book("source_b/42") else {
            throw Failure("Resize lost selection")
        }
        shelf.choose("denied")
        try await capture("Denied", window)
        shelf.choose("empty")
        try await capture("Empty", window)
        shelf.choose("home")
        window.setContentSize(wide)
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
        guard second.attachedSheet != nil else { throw Failure("Missing layout sheet") }
        try await capture("Editor", second)
        shelf.draft?.move("local.weekly_b", by: -2)
        other.draft?.setHidden(true, for: "local.read")
        shelf.save()
        guard other.isStale else { throw Failure("Stale draft not detected") }
        other.save()
        guard other.draft != nil, other.workspace.layout.current.hidden.isEmpty else {
            throw Failure("Stale draft overwrote layout")
        }
        try await capture("Conflict", second)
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
