import XCTest

final class HomeUITests: XCTestCase {
    private let minimumTarget: CGFloat = 44

    @MainActor
    private func launch(largeText: Bool = false, reviewArguments: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-homeSamples", "-freshScene"] + reviewArguments
        if largeText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
        }
        app.launch()
        let picker = app.buttons["scene-picker"]
        XCTAssertTrue(picker.waitForExistence(timeout: 10))
        XCTAssertTrue(picker.isHittable)
        XCTAssertGreaterThanOrEqual(picker.frame.width, minimumTarget)
        XCTAssertGreaterThanOrEqual(picker.frame.height, minimumTarget)
        // No heading or partial row should scroll under the scene control, even with enlarged type.
        let shelf = app.scrollViews.firstMatch
        XCTAssertTrue(shelf.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(shelf.frame.maxY, picker.frame.minY)
        return app
    }

    @MainActor
    private func tap(_ id: String, in app: XCUIApplication) {
        let button = app.buttons[id]
        _ = button.waitForExistence(timeout: 2)
        let list = app.collectionViews.firstMatch
        let isScenario = id.hasPrefix("scenario.")
        let viewport: XCUIElement = isScenario && list.exists ? list : app
        // isHittable can be true for a sliver of a row behind the home indicator.
        let safe = viewport.frame.insetBy(dx: 0, dy: isScenario ? 32 : 0)
        for _ in 0..<8 {
            if button.exists && button.isHittable {
                if !isScenario || safe.intersection(button.frame).height >= minimumTarget { break }
            }
            viewport.swipeUp(velocity: .slow)
        }
        XCTAssertTrue(button.isHittable, "Missing or unreachable button \(id)")
        if isScenario { XCTAssertGreaterThanOrEqual(safe.intersection(button.frame).height, minimumTarget) }
        button.tap()
    }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = name
        image.lifetime = .keepAlways
        add(image)
    }

    @MainActor
    private func checkWeeklyLayout(in app: XCUIApplication, largeText: Bool = false) {
        let list = app.staticTexts["panel.local.weekly_a.RankedList"]
        let grid = app.staticTexts["panel.local.weekly_b.ComicGrid"]
        XCTAssertTrue(list.waitForExistence(timeout: 5))
        XCTAssertTrue(grid.waitForExistence(timeout: 5))
        if app.frame.width >= 744 && !largeText {
            XCTAssertEqual(list.frame.minY, grid.frame.minY, accuracy: 2)
            XCTAssertLessThan(list.frame.maxX, grid.frame.minX)
        } else {
            XCTAssertLessThan(list.frame.maxY, grid.frame.minY)
            if !largeText && app.frame.height >= 870 {
                XCTAssertLessThanOrEqual(grid.frame.maxY, app.buttons["scene-picker"].frame.minY)
            }
        }
    }

    @MainActor
    func testResumeAndBackground() {
        let app = launch()
        checkWeeklyLayout(in: app)
        capture("Home", app)
        tap("book.local.read.source_a.42", in: app)
        let position = app.staticTexts["reader.position"]
        XCTAssertTrue(position.waitForExistence(timeout: 5))
        XCTAssertEqual(position.label, "第 2 组 · 第 12 话 · 第 38 页")
        capture("Resume", app)
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 5) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(position.waitForExistence(timeout: 5))
        XCTAssertEqual(position.label, "第 2 组 · 第 12 话 · 第 38 页")
    }

    @MainActor
    func testUnsupportedGridFallsBackToList() {
        let app = launch(reviewArguments: ["-reviewReduced"])
        tap("scene-picker", in: app)
        tap("scenario.empty", in: app)
        XCTAssertTrue(app.staticTexts["status.local.read.empty"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["status.local.weekly_a.empty"].exists)
        XCTAssertFalse(app.buttons["book.local.read.source_a.42"].exists)
        capture("Empty reduced transparency", app)
        tap("scene-picker", in: app)
        tap("scenario.unknown-view", in: app)
        let list = app.staticTexts["panel.local.weekly_b.ComicList"]
        XCTAssertTrue(list.waitForExistence(timeout: 5))
        let last = app.buttons["book.local.weekly_b.source_b.11"]
        if !last.isHittable || last.frame.maxY > app.buttons["scene-picker"].frame.minY { app.swipeUp() }
        XCTAssertTrue(last.isHittable)
        XCTAssertLessThanOrEqual(last.frame.maxY, app.buttons["scene-picker"].frame.minY)
        capture("Fallback", app)
        tap("book.local.weekly_b.source_b.42", in: app)
        let name = app.staticTexts["destination.title"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        XCTAssertEqual(name.label, "山间来信")
    }

    @MainActor
    func testSameIDInBothSources() {
        let app = launch(reviewArguments: ["-reviewDark"])
        capture("Home dark", app)
        tap("scene-picker", in: app)
        XCTAssertTrue(app.buttons["scenario.same-id"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["scenario.home"].isSelected)
        XCTAssertFalse(app.buttons["scenario.same-id"].isSelected)
        capture("Scenes dark", app)
        tap("scenario.same-id", in: app)
        for (key, title) in [("a", "远行"), ("b", "山间来信")] {
            tap("book.local.weekly_\(key).source_\(key).42", in: app)
            let name = app.staticTexts["destination.title"]
            XCTAssertTrue(name.waitForExistence(timeout: 5))
            XCTAssertEqual(name.label, title)
            XCTAssertEqual(app.staticTexts["detail.source"].label, "漫画源 \(key.uppercased()) · ID 42")
            capture("Details \(key.uppercased()) dark", app)
            app.navigationBars.buttons.element(boundBy: 0).tap()
        }
    }

    @MainActor
    func testAccessibilitySizeAndRevokedAccess() {
        let app = launch(largeText: true)
        let resume = app.buttons["book.local.read.source_a.42"]
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        XCTAssertTrue(resume.label.contains("第 38 页"))
        checkWeeklyLayout(in: app, largeText: true)
        // The artwork and enlarged text must stack vertically, not shrink to fit a row.
        XCTAssertGreaterThan(resume.frame.height, 240)
        capture("Large type", app)
        tap("scene-picker", in: app)
        let first = app.buttons["scenario.home"]
        XCTAssertTrue(first.waitForExistence(timeout: 5))
        XCTAssertTrue(first.isSelected)
        XCTAssertGreaterThanOrEqual(first.frame.height, minimumTarget)
        capture("Scenes large type", app)
        tap("scenario.denied", in: app)
        XCTAssertTrue(app.staticTexts["status.local.read.denied"].waitForExistence(timeout: 5))
        XCTAssertFalse(resume.exists)
        XCTAssertFalse(app.buttons["book.local.weekly_a.source_a.42"].exists)
        capture("Denied", app)
        tap("book.local.weekly_b.source_b.42", in: app)
        let name = app.staticTexts["destination.title"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        XCTAssertEqual(name.label, "山间来信")
    }
}
