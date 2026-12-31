#if C2_SIMULATOR_INPUT && targetEnvironment(simulator)
import XCTest
import UIKit

/// Run with apple/test-ios.sh inputs on disposable simulator devices.
@MainActor
final class SimulatorInputTests: XCTestCase {
    private let picker = "scene-picker"
    private let a = "panel.local.weekly_a.RankedList"
    private let b = "panel.local.weekly_b.ComicGrid"
    private let resume = "book.local.read.source_a.42"
    private let firstB = "book.local.weekly_b.source_b.42"

    private func launch() -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-homeSamples", "-freshScene"]
        app.launch()
        XCTAssertTrue(app.buttons[picker].waitForExistence(timeout: 8))
        return app
    }

    private func capture(_ name: String, _ screenshot: XCUIScreenshot) {
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testVoiceOverReadingOrder() throws {
        try readShelf(hideA: false)
    }

    func testVoiceOverSkipsHiddenChart() throws {
        try readShelf(hideA: true)
    }

    private func readShelf(hideA: Bool) throws {
        guard #available(iOS 27, *) else { throw XCTSkip("VoiceOver testing requires iOS 27") }
        let service = XCUIDevice.shared.voiceOverService
        try XCTSkipIf(service.isEnabled, "Leave an existing VoiceOver session unchanged")
        let app = launch()
        if hideA {
            app.buttons[picker].tap()
            app.buttons["scenario.hide-one"].tap()
            XCTAssertTrue(app.buttons[firstB].waitForExistence(timeout: 5))
            XCTAssertFalse(app.staticTexts[a].exists)
        }
        let heading = "继续阅读"
        var expected = [heading, "远行，漫画源 A，第 2 组，第 12 话，第 38 页"]
        func chart(_ source: String, _ titles: [String]) -> [String] {
            ["本周热门 · 漫画源 " + source] + titles.enumerated().map { index, name in
                "\(name)，漫画源 \(source)，第 \(index + 1) 名"
            }
        }
        if !hideA { expected += chart("A", ["远行", "风眼", "雾港旧事", "昼夜航线"]) }
        expected += chart("B", ["山间来信", "雨停之前", "花房日记", "夏末车站"])
        expected.append("切换场景")

        continueAfterFailure = true
        try service.enable()
        defer {
            do { if service.isEnabled { try service.disable() } }
            catch { XCTFail("Could not turn off test VoiceOver: \(error)") }
        }
        XCTAssertTrue(service.isEnabled)
        Thread.sleep(forTimeInterval: 1)
        var speech = try service.currentSpeech().utterance
        // Dismissing the scenario picker can return focus to its button.
        if speech.contains("切换场景") {
            for _ in 0..<18 {
                speech = try service.moveBackward().utterance
                if speech.hasPrefix(heading) { break }
            }
        }
        var focused: [String] = []
        for _ in 0..<20 {
            if !focused.isEmpty || speech.hasPrefix(heading) { focused.append(speech) }
            if speech.contains("切换场景") { break }
            speech = try service.moveForward().utterance
        }
        try service.disable()
        let report = XCTAttachment(string: focused.joined(separator: "\n"))
        report.name = hideA ? "VoiceOverHidden" : "VoiceOverHome"
        report.lifetime = .keepAlways
        add(report)
        print("C2 VoiceOver", hideA, focused)
        XCTAssertEqual(focused.count, expected.count, focused.joined(separator: "\n"))
        for (spoken, label) in zip(focused, expected) {
            XCTAssertTrue(spoken.contains(label), "Expected \(label), heard \(spoken)")
            if label.contains("第 38 页") { XCTAssertTrue(spoken.contains("继续阅读")) }
            if label.hasSuffix(" 名") { XCTAssertTrue(spoken.contains("打开作品详情")) }
        }
        XCTAssertTrue(focused.last?.contains(hideA ? "隐藏 A 源" : "续读和双源周榜") == true)
    }

    func testKeyboard() throws {
        guard #available(iOS 18, *) else { throw XCTSkip("Requires iPadOS 18") }
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "iPad keyboard commands")
        let app = launch()
        app.typeKey("l", modifierFlags: [.command, .shift])
        let home = app.buttons["scenario.home"]
        XCTAssertTrue(home.waitForExistence(timeout: 5))
        app.typeKey(".", modifierFlags: .command)
        XCTAssertTrue(home.waitForNonExistence(timeout: 4))
        XCTAssertTrue(app.buttons[resume].isHittable)
        app.typeKey("r", modifierFlags: [.command, .shift])
        let position = app.staticTexts["reader.position"]
        XCTAssertTrue(position.waitForExistence(timeout: 5))
        XCTAssertEqual(position.label, "第 2 组 · 第 12 话 · 第 38 页")
        app.typeKey("[", modifierFlags: .command)
        XCTAssertTrue(app.buttons[picker].waitForExistence(timeout: 5))
        XCTAssertFalse(position.exists)
        app.buttons[picker].tap()
        app.buttons["scenario.hide-one"].tap()
        XCTAssertTrue(app.buttons[firstB].waitForExistence(timeout: 5))
        app.buttons[firstB].tap()
        let title = app.staticTexts["destination.title"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertEqual(title.label, "山间来信")
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 8) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertEqual(title.label, "山间来信")
        app.typeKey("[", modifierFlags: .command)
        XCTAssertTrue(app.buttons[picker].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts[a].exists)
        XCTAssertTrue(app.staticTexts[b].exists)
        capture("KeyboardBack", app.screenshot())
    }

    #if C2_HARDWARE_KEYS
    /// The input suite owns this simulator. Leave other devices and existing settings alone.
    private func enableFullKeyboardAccess() {
        let name = ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] ?? ""
        XCTAssertTrue(name.hasPrefix("ReVenera-Keyboard-") && name.hasSuffix("-iPad"),
                      "Use apple/test-ios.sh keyboard on a disposable iPad")
        let settings = XCUIApplication(bundleIdentifier: "com.apple.Preferences")
        settings.launch()
        for labels in [
            ["Accessibility", "无障碍", "辅助功能"],
            ["Keyboards & Typing", "键盘与键入"],
            ["Full Keyboard Access", "全键盘控制"]
        ] {
            let option = settings.descendants(matching: .any)
                .matching(NSPredicate(format: "label IN %@", labels)).firstMatch
            XCTAssertTrue(option.waitForExistence(timeout: 5), labels[0])
            option.tap()
        }
        let toggle = settings.switches["FKAEnabledSwitch"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        func state() -> String? { toggle.value.map { String(describing: $0) } }
        XCTAssertEqual(state(), "0", "Expected a new simulator with Full Keyboard Access off")
        // The switch element covers the full row, including its label.
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.94, dy: 0.5)).tap()
        waitUntil { state() == "1" }
        capture("KeyboardAccess", settings.screenshot())
    }

    @available(iOS 18, *)
    func testHardwareKeyboard() {
        let app = launch()
        let home = app.buttons["scenario.home"]
        let scene = app.buttons[picker]
        func cancel(_ label: String, _ shot: String) {
            scene.tap()
            XCTAssertTrue(home.waitForExistence(timeout: 5))
            print("C2-SEND Esc")
            XCTAssertTrue(home.waitForNonExistence(timeout: 8))
            XCTAssertTrue(scene.waitForExistence(timeout: 5))
            XCTAssertEqual(scene.value as? String, label)
            capture(shot, app.screenshot())
        }
        cancel("续读和双源周榜", "Escape")
        scene.tap()
        app.buttons["scenario.hide-one"].tap()
        XCTAssertTrue(scene.waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts[a].exists)
        cancel("隐藏 A 源", "EscapeHidden")
        XCTAssertTrue(app.buttons[firstB].isHittable)
        enableFullKeyboardAccess()
        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 5))
    }

    // Run only after the standalone keyboard has activated a book. Launching
    // with -freshScene here would discard the state being verified.
    func testKeyboardDestination() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.activate()
        let title = app.staticTexts["destination.title"]
        XCTAssertTrue(title.waitForExistence(timeout: 8))
        XCTAssertEqual(title.label, "花房日记")
        XCTAssertEqual(app.staticTexts["detail.source"].label, "漫画源 B · ID 66")
        capture("BookOpened", app.screenshot())
    }
    #endif

    func testWindowTilingAndSelection() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "iPad windowing")
        let app = launch()
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        let shelf = app.windows.containing(.button, identifier: picker)
        let initial = shelf.firstMatch
        waitUntil { initial.frame.width > initial.frame.height }
        assertLayout(in: initial, paired: true)
        let frame = initial.frame
        captureLandscape("Wide")

        // Use the system resize handle, so the real window crosses the paired-chart breakpoint.
        drag(in: app, from: CGPoint(x: frame.maxX - 9, y: frame.maxY - 9),
             to: CGPoint(x: frame.width * 0.59, y: frame.maxY - 10))
        waitUntil { initial.frame.width < 744 }
        assertLayout(in: initial, paired: false)
        captureLandscape("Narrow")
        app.buttons[picker].tap()
        app.buttons["scenario.hide-one"].tap()
        waitUntil { !app.staticTexts[a].exists && app.buttons[picker].isHittable }
        XCTAssertTrue(app.buttons["new-home-window"].isHittable)
        app.typeKey("n", modifierFlags: .command)

        let normal = "续读和双源周榜"
        let hidden = "隐藏 A 源"
        func window(_ label: String) throws -> XCUIElement {
            try XCTUnwrap(shelf.allElementsBoundByIndex.first { $0.buttons[picker].value as? String == label })
        }
        waitUntil { shelf.count == 2 }
        let front = try window(normal).frame
        XCTAssertTrue(try window(hidden).exists)

        tile(in: app, front: front)
        waitUntil { shelf.allElementsBoundByIndex.filter { $0.frame.height > frame.height * 0.9 }.count == 2 }
        let left = try window(normal)
        let right = try window(hidden)
        let halves = (left.frame, right.frame)
        XCTAssertEqual(halves.0.width, halves.1.width, accuracy: 4)
        XCTAssertLessThan(halves.0.maxX, halves.1.minX)
        assertLayout(in: left, paired: false)
        XCTAssertFalse(right.staticTexts[a].exists)
        XCTAssertTrue(right.staticTexts[b].exists)
        print("C2 halves", halves)
        captureLandscape("Split")

        drag(in: app, from: CGPoint(x: frame.midX, y: frame.midY),
             to: CGPoint(x: frame.width * 0.69, y: frame.midY))
        waitUntil { ((try? window(normal).frame.width) ?? 0) > 744 }
        let wide = try window(normal)
        let small = try window(hidden)
        print("C2 resized", wide.frame, small.frame)
        assertLayout(in: wide, paired: true)
        XCTAssertFalse(small.staticTexts[a].exists)
        XCTAssertTrue(small.staticTexts[b].exists)
        captureLandscape("Resized")

        let divider = (wide.frame.maxX + small.frame.minX) / 2
        wide.buttons[resume].tap()
        XCTAssertTrue(app.staticTexts["reader.position"].waitForExistence(timeout: 5))
        try window(hidden).buttons[firstB].tap()
        let titles = app.staticTexts.matching(identifier: "destination.title")
        waitUntil { titles.count == 2 }
        func checkSelections() {
            let order = titles.allElementsBoundByIndex.sorted { $0.frame.minX < $1.frame.minX }
            XCTAssertEqual(order.map(\.label), ["远行", "山间来信"])
            XCTAssertEqual(app.staticTexts["reader.position"].label, "第 2 组 · 第 12 话 · 第 38 页")
            XCTAssertTrue(app.staticTexts.matching(identifier: "detail.source").allElementsBoundByIndex
                .contains { $0.label == "漫画源 B · ID 42" })
        }
        checkSelections()
        drag(in: app, from: CGPoint(x: divider, y: frame.midY),
             to: CGPoint(x: frame.width * 0.38, y: frame.midY))
        let details = app.windows.containing(.staticText, identifier: "destination.title")
        waitUntil { details.allElementsBoundByIndex.contains { $0.frame.minX > 0 && $0.frame.width > 744 } }
        checkSelections()
        print("C2 selections", details.allElementsBoundByIndex.map(\.frame))
        captureLandscape("Independent")
    }


    private func launchReader() -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-freshScene"]
        app.launch()
        XCTAssertTrue(app.buttons["home.import"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons[picker].exists)
        return app
    }

    func testReaderVoiceOver() throws {
        guard #available(iOS 27, *) else { throw XCTSkip("Requires iOS 27") }
        let service = XCUIDevice.shared.voiceOverService
        try XCTSkipIf(service.isEnabled, "Leave an existing VoiceOver session unchanged")
        // Start the service before opening the scene. A fresh simulator may need a
        // second connection before even the first focused element can be spoken.
        defer {
            do { if service.isEnabled { try service.disable() } }
            catch { XCTFail("Could not turn off test VoiceOver: \(error)") }
        }
        func start() throws -> (XCUIApplication, String) {
            // On iPad, focus the new window before enabling VoiceOver. Otherwise
            // the system may keep focus on its bottom-right resize handle.
            let window = UIDevice.current.userInterfaceIdiom == .pad ? launchReader() : nil
            try service.enable()
            let app = window ?? launchReader()
            Thread.sleep(forTimeInterval: 1)
            return (app, try service.currentSpeech().utterance)
        }
        let initial: (XCUIApplication, String)
        do {
            initial = try start()
        } catch let error as NSError where error.code == 3 &&
            ["com.apple.xctest.voiceoverservice", "AXVoiceOverAutomationErrorDomain"].contains(error.domain) {
            print("No initial VoiceOver focus, reconnecting once:", error)
            if service.isEnabled { try service.disable() }
            initial = try start()
        }
        let (app, first) = initial
        let targets = ["从一本漫画开始", "导入漫画", "本地漫画", "阅读历史", "追更", "图片收藏", "管理漫画源"]
        var lines = [String]()
        var next = 0
        var speech = first
        if speech.contains("调整ReVenera大小") || speech.localizedCaseInsensitiveContains("Resize ReVenera") {
            for _ in 0..<18 {
                speech = try service.moveBackward().utterance
                if speech.contains(targets[0]) { break }
            }
        }
        for index in 0..<44 {
            print("Reader focus", index, speech)
            lines.append(speech)
            if speech.contains(targets[next]) { next += 1 }
            if next == targets.count { break }
            speech = try service.moveForward().utterance
        }
        let report = XCTAttachment(string: lines.joined(separator: "\n"))
        report.name = "ReaderSpeech"
        report.lifetime = .keepAlways
        add(report)
        print("Reader speech", lines)
        capture("ReaderSpeech", app.screenshot())
        XCTAssertFalse(lines.contains { $0.contains("切换场景") })
        XCTAssertEqual(next, targets.count, lines.joined(separator: "\n"))
    }

    func testReaderWindowTiling() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "iPad windowing")
        let app = launchReader()
        let initial = app.windows.containing(.button, identifier: "home.import").firstMatch
        let portrait = initial.frame
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        // During rotation the accessibility frame can become wider than it is tall
        // before the resize handle has actually reached the bottom right.
        waitUntil {
            let size = initial.frame.size
            return abs(size.width - portrait.height) < 1 && abs(size.height - portrait.width) < 1
                && app.buttons["reader.new-window"].firstMatch.isHittable
        }
        let frame = initial.frame
        captureLandscape("ReaderWide")
        drag(in: app, from: CGPoint(x: frame.maxX - 9, y: frame.maxY - 9),
             to: CGPoint(x: frame.width * 0.59, y: frame.maxY - 10))
        waitUntil { initial.frame.width < 744 && app.tabBars.firstMatch.exists }
        captureLandscape("ReaderNarrow")
        app.typeKey("n", modifierFlags: .command)
        let windows = app.windows.containing(.button, identifier: "home.import")
        // Two compact windows can open exactly on top of one another. The background
        // window can also have a smaller frame while parked in the system switcher.
        waitUntil { windows.count == 2 }
        func visibleWindow() -> XCUIElement? {
            windows.allElementsBoundByIndex.first {
                $0.frame.height > frame.height / 2 && $0.buttons["home.import"].firstMatch.isHittable
            }
        }
        waitUntil { visibleWindow() != nil }
        let front = try XCTUnwrap(visibleWindow()).frame
        print("Reader windows", windows.allElementsBoundByIndex.map(\.frame), "front", front)
        captureLandscape("ReaderWindows")
        tile(in: app, front: front)
        waitUntil { windows.allElementsBoundByIndex.filter { $0.frame.height > frame.height * 0.9 }.count == 2 }
        let halves = windows.allElementsBoundByIndex.sorted { $0.frame.minX < $1.frame.minX }
        XCTAssertEqual(halves[0].frame.width, halves[1].frame.width, accuracy: 4)
        let divider = (halves[0].frame.maxX + halves[1].frame.minX) / 2
        waitUntil { halves.allSatisfy { $0.tabBars.firstMatch.exists } }
        let right = halves[1].buttons["home.settings"].firstMatch
        right.tap()
        XCTAssertTrue(app.buttons["settings.edit"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["quick.local"].firstMatch.tap()
        let local = app.buttons["local.import"].firstMatch
        XCTAssertTrue(local.waitForExistence(timeout: 5))
        captureLandscape("ReaderSplit")
        drag(in: app, from: CGPoint(x: divider, y: frame.midY),
             to: CGPoint(x: frame.width * 0.69, y: frame.midY))
        waitUntil { app.windows.containing(.button, identifier: "local.import").firstMatch.frame.width > 744 }
        XCTAssertTrue(local.isHittable)
        XCTAssertTrue(app.buttons["settings.edit"].firstMatch.isHittable)
        XCTAssertLessThan(local.frame.midX, app.buttons["settings.edit"].firstMatch.frame.midX)
        captureLandscape("ReaderResized")
    }

    #if C2_HARDWARE_KEYS
    @available(iOS 18, *)
    func testReaderHardwareKeyboard() {
        let app = launchReader()
        app.typeKey("l", modifierFlags: [.command, .shift])
        let sheet = app.buttons["edit.cancel"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        print("C2-SEND Esc")
        XCTAssertTrue(sheet.waitForNonExistence(timeout: 8))
        XCTAssertTrue(app.buttons["quick.local"].firstMatch.isHittable)
        capture("ReaderEscape", app.screenshot())
        enableFullKeyboardAccess()
        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 5))
    }

    func testReaderKeyboardDestination() {
        let app = XCUIApplication()
        app.activate()
        capture("ReaderKeyboardSelection", app.screenshot())
        XCTAssertTrue(app.buttons["local.import"].firstMatch.waitForExistence(timeout: 5), app.debugDescription)
    }
    #endif

    private func tile(in app: XCUIApplication, front: CGRect) {
        // Window controls belong to the simulator's SpringBoard, not the app.
        let system = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        point(in: app, at: CGPoint(x: front.minX + 50, y: front.minY + 53)).press(forDuration: 1.2)
        let labels = ["左右", "Left & Right", "Left and Right", "Side by Side"]
        let tile = system.buttons.matching(NSPredicate(format: "label IN %@", labels)).firstMatch
        XCTAssertTrue(tile.waitForExistence(timeout: 5))
        tile.tap()
    }

    private func assertLayout(in window: XCUIElement, paired: Bool) {
        let first = window.staticTexts[a]
        let second = window.staticTexts[b]
        XCTAssertTrue(first.waitForExistence(timeout: 6))
        XCTAssertTrue(second.waitForExistence(timeout: 6))
        XCTAssertEqual(window.frame.width >= 744, paired)
        print("C2 layout", window.frame, first.frame, second.frame)
        if paired {
            XCTAssertEqual(first.frame.minY, second.frame.minY, accuracy: 2)
            XCTAssertLessThan(first.frame.maxX, second.frame.minX)
        } else {
            XCTAssertLessThan(first.frame.maxY, second.frame.minY)
        }
    }

    private func point(in app: XCUIApplication, at position: CGPoint) -> XCUICoordinate {
        let window = app.windows.firstMatch
        let frame = window.frame
        return window.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: position.x - frame.minX, dy: position.y - frame.minY))
    }

    private func drag(in app: XCUIApplication, from start: CGPoint, to end: CGPoint) {
        point(in: app, at: start).press(forDuration: 0.2, thenDragTo: point(in: app, at: end),
            withVelocity: 600, thenHoldForDuration: 0.6)
    }

    private func waitUntil(file: StaticString = #filePath, line: UInt = #line, _ condition: () -> Bool) {
        let end = Date().addingTimeInterval(8)
        repeat {
            if condition() { return }
            Thread.sleep(forTimeInterval: 0.2)
        } while Date() < end
        XCTFail("Window or scene did not settle", file: file, line: line)
    }

    private func captureLandscape(_ name: String) {
        let shot = XCUIScreen.main.screenshot()
        let image = shot.image
        // On iPad the screen capture may be stored in the panel's native portrait orientation.
        guard let pixels = image.cgImage, pixels.height > pixels.width else {
            capture(name, shot)
            return
        }
        let size = CGSize(width: pixels.height, height: pixels.width)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let rotated = UIImage(cgImage: pixels, scale: 1, orientation: .left)
        let png = UIGraphicsImageRenderer(size: size, format: format).pngData { _ in
            rotated.draw(in: CGRect(origin: .zero, size: size))
        }
        let attachment = XCTAttachment(data: png, uniformTypeIdentifier: "public.png")
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
#endif
