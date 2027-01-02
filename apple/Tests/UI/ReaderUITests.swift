import XCTest

/// Test normal navigation separately from C1. Book selection uses a disposable demo library.
@MainActor
final class ReaderUITests: XCTestCase {
    private func launch(_ arguments: [String] = [], isolated: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-freshScene"] + arguments
        if isolated { app.launchEnvironment["REVENERA_ARCHIVE_TEST"] = UUID().uuidString }
        app.launch()
        XCTAssertTrue(app.buttons["home.settings"].firstMatch.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertFalse(app.buttons["scene-picker"].exists)
        return app
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = "Reader-" + name
        image.lifetime = .keepAlways
        add(image)
    }

    private func tab(_ app: XCUIApplication, _ id: String, _ label: String) {
        let sidebar = app.buttons["tab." + id].firstMatch
        if sidebar.exists && sidebar.isHittable {
            let bar = app.tabBars.firstMatch
            XCTAssertFalse(bar.exists && bar.isHittable)
            sidebar.tap()
            return
        }
        let item = app.tabBars.buttons[label].firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 5), app.debugDescription)
        item.tap()
    }

    func testResumeComicAfterProcessRestart() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        let sample = try XCTUnwrap(Bundle(for: ReaderUITests.self).url(forResource: "chapters", withExtension: "cbz"))
        app.launchArguments = ["-freshScene"]
        app.launchEnvironment["REVENERA_ARCHIVE_TEST"] = UUID().uuidString
        app.launchEnvironment["REVENERA_ARCHIVE_DATA"] = try Data(contentsOf: sample).base64EncodedString()
        func seePage(_ number: Int) {
            let image = app.images["comic.page.\(number)"].firstMatch
            XCTAssertTrue(image.waitForExistence(timeout: 10), app.debugDescription)
            if number == 3 { XCTAssertEqual(image.label, "卷二 · 第10话 · 第 1 / 2 页") }
        }
        app.launch()
        let book = app.buttons["work.local.分卷.cbz"].firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10), app.debugDescription)
        book.tap()
        app.buttons["work.open"].firstMatch.tap()
        seePage(1)
        app.buttons["comic.next"].firstMatch.tap()
        seePage(2)
        app.buttons["comic.next"].firstMatch.tap()
        seePage(3)
        capture(app, "ThirdComicPage")
        app.buttons["reader.close"].firstMatch.tap()
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "REVENERA_ARCHIVE_DATA")
        app.launch()
        let resume = app.buttons["home.resume"].firstMatch
        XCTAssertTrue(resume.waitForExistence(timeout: 10), app.debugDescription)
        resume.tap()
        seePage(3)
        capture(app, "ReopenedComicPage")
        app.buttons["comic.previous"].firstMatch.tap()
        seePage(2)
    }

    func testRequireUnlockBeforePresentingLibrary() {
        let app = XCUIApplication()
        app.launchArguments = ["-freshScene", "-reviewLocked"]
        app.launchEnvironment["REVENERA_ARCHIVE_TEST"] = UUID().uuidString
        app.launch()
        XCTAssertTrue(app.buttons["privacy.unlock"].firstMatch.waitForExistence(timeout: 12))
        XCTAssertFalse(app.buttons["home.settings"].exists)
        XCTAssertFalse(app.buttons["home.import"].exists)
        capture(app, "Locked")
    }

    func testRestoreBackupIntoSecondLibrary() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        let sample = try XCTUnwrap(Bundle(for: ReaderUITests.self).url(forResource: "chapters", withExtension: "cbz"))
        app.launchArguments = ["-freshScene"]
        app.launchEnvironment["REVENERA_ARCHIVE_DATA"] = try Data(contentsOf: sample).base64EncodedString()
        app.launchEnvironment["REVENERA_TRANSFER_TEST"] = UUID().uuidString

        func tap(_ id: String) {
            let item = app.descendants(matching: .any).matching(identifier: id).firstMatch
            for _ in 0..<3 {
                if item.waitForExistence(timeout: 3) && item.isHittable { break }
                app.swipeUp()
            }
            XCTAssertTrue(item.waitForExistence(timeout: 8), id)
            item.tap()
        }
        func wait(_ id: String) {
            XCTAssertTrue(app.descendants(matching: .any).matching(identifier: id).firstMatch
                .waitForExistence(timeout: 12), id)
        }
        func start() {
            app.launch()
            wait("home.settings")
        }
        app.launchEnvironment["REVENERA_ARCHIVE_TEST"] = UUID().uuidString
        start()
        tap("work.local.分卷.cbz")
        tap("work.open")
        wait("comic.page.1")
        tap("comic.next")
        wait("comic.page.2")
        tap("comic.next")
        wait("comic.page.3")
        tap("reader.close")
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "REVENERA_ARCHIVE_DATA")
        start()
        tap("home.settings")
        tap("preferences.backup")
        tap("backup.test.save")
        wait("backup.notice")
        app.terminate()
        app.launchEnvironment["REVENERA_ARCHIVE_TEST"] = UUID().uuidString
        app.launchEnvironment["REVENERA_ARCHIVE_DATA"] = try Data(contentsOf: sample).base64EncodedString()
        start()
        XCTAssertFalse(app.buttons["home.resume"].exists)
        tap("home.settings")
        tap("preferences.backup")
        tap("backup.test.load")
        wait("backup.apply")
        capture(app, "BackupPreview")
        tap("backup.apply")
        wait("backup.notice")
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "REVENERA_ARCHIVE_DATA")
        start()
        tap("home.resume")
        let page = app.images["comic.page.3"].firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 12))
        XCTAssertEqual(page.label, "卷二 · 第10话 · 第 1 / 2 页")
        capture(app, "RestoredBackup")
    }

    func testResumeLocalPDFPageAfterProcessRestart() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-freshScene"]
        app.launchEnvironment["REVENERA_PDF_TEST"] = UUID().uuidString
        func openBook() {
            app.launch()
            let title = app.buttons["work.local.云端.pdf"].firstMatch
            XCTAssertTrue(title.waitForExistence(timeout: 10), app.debugDescription)
            title.tap()
            let read = app.buttons["work.open"]
            XCTAssertTrue(read.waitForExistence(timeout: 5))
            read.tap()
        }
        func confirm(_ number: Int) {
            // A cold PDFKit hierarchy can take several seconds to become queryable on iPad.
            let label = "第 \(number) 页，共 2 页"
            let page = app.staticTexts.matching(identifier: "reader.page")
                .matching(NSPredicate(format: "label == %@", label)).firstMatch
            XCTAssertTrue(page.waitForExistence(timeout: 20), app.debugDescription)
        }
        openBook()
        confirm(1)
        app.buttons["reader.next"].tap()
        confirm(2)
        capture(app, "SecondPage")
        app.terminate()
        openBook()
        confirm(2)
        capture(app, "ReopenedPage")
        app.buttons["reader.previous"].tap()
        confirm(1)
    }

    private func toggleModule(_ name: String, in app: XCUIApplication) {
        tapSwitch(app.switches["edit." + name].firstMatch, in: app)
    }

    private func tapSwitch(_ control: XCUIElement, in app: XCUIApplication) {
        XCTAssertTrue(control.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertTrue(control.isHittable)
        // SwiftUI exposes the whole row. Resolve the switch frame once so
        // XCTest doesn't keep rediscovering a changing Form during the tap.
        let row = control.frame
        let window = app.windows.firstMatch
        let origin = window.frame.origin
        window.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: row.minX + row.width * 0.94 - origin.x,
                                 dy: row.midY - origin.y)).tap()
    }

    func testEmptyLibraryAndFolderCancellation() {
        let app = launch(isolated: true)
        XCTAssertTrue(app.buttons["home.import"].isHittable)
        XCTAssertFalse(app.staticTexts["远行"].exists)
        capture(app, "Home")
        let shortcut = app.buttons["quick.local"].firstMatch
        XCTAssertTrue(shortcut.waitForExistence(timeout: 5))
        shortcut.tap()
        let page = app.navigationBars["本地漫画"].firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 5))
        let folder = app.buttons["local.folder"].firstMatch
        XCTAssertTrue(folder.waitForExistence(timeout: 5))
        XCTAssertTrue(folder.isHittable, app.debugDescription)
        folder.tap()
        let cancel = app.alerts.buttons["取消"].firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 5), app.debugDescription)
        cancel.tap()
        XCTAssertTrue(app.buttons["local.import"].firstMatch.isHittable)
        page.buttons.firstMatch.tap()
        XCTAssertTrue(shortcut.waitForExistence(timeout: 5))
    }

    func testEmptyLibraryAndHomeEditing() {
        let app = launch(isolated: true)
        app.buttons["home.edit"].firstMatch.tap()
        toggleModule("shortcuts", in: app)
        app.buttons["edit.cancel"].tap()
        XCTAssertTrue(app.buttons["quick.local"].waitForExistence(timeout: 5))
        app.buttons["home.edit"].firstMatch.tap()
        toggleModule("shortcuts", in: app)
        toggleModule("recent", in: app)
        app.buttons["edit.done"].tap()
        XCTAssertTrue(app.buttons["home.local"].firstMatch.waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["home.settings"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["home.edit"].firstMatch.exists)
        XCTAssertTrue(app.buttons["home.addModules"].firstMatch.waitForExistence(timeout: 5))
        let direct = app.buttons["home.local"]
        XCTAssertTrue(direct.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["quick.local"].exists)
        direct.tap()
        XCTAssertTrue(app.buttons["local.import"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["local.folder"].firstMatch.isHittable)
        app.navigationBars["本地漫画"].buttons.firstMatch.tap()
        app.buttons["home.edit"].firstMatch.tap()
        app.buttons["恢复默认"].tap()
        app.buttons["edit.done"].tap()
        XCTAssertTrue(app.buttons["quick.local"].waitForExistence(timeout: 5))
    }

    func testLargeTextAndSourceManagement() {
        let app = launch(["-reviewDark", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
        let sources = app.buttons["home.sources"]
        for _ in 0..<5 {
            if sources.isHittable && sources.frame.maxY < app.frame.maxY - 100 { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        XCTAssertTrue(sources.isHittable)
        capture(app, "Large")
        sources.tap()
        XCTAssertTrue(app.staticTexts["暂无漫画源"].waitForExistence(timeout: 5))
        app.buttons["link.local"].firstMatch.tap()
        XCTAssertTrue(app.buttons["local.import"].waitForExistence(timeout: 5))
    }

    func testMixedHomeKeepsSourceAndGrantAfterRestart() {
        let app = launch(["-browseReview", "-homeSourceReview"], isolated: true)
        func card(_ key: String) -> XCUIElement {
            let condition = NSPredicate(format: "identifier BEGINSWITH 'module.book.' AND identifier ENDSWITH %@",
                                        "." + key + ".007")
            let item = app.buttons.matching(condition).firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 15), app.debugDescription)
            return item
        }
        let enabled = card("f5_a")
        let title = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", "漫画源推荐")).firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertFalse(app.staticTexts["从一本漫画开始"].exists)
        let importer = app.buttons["home.import"].firstMatch
        XCTAssertTrue(importer.waitForExistence(timeout: 5))
        XCTAssertLessThan(enabled.frame.minY, importer.frame.minY)
        XCTAssertTrue(enabled.isEnabled)
        XCTAssertFalse(card("b2_other").isEnabled)
        let original = enabled.identifier
        app.terminate()
        app.launchArguments = ["-freshScene", "-browseReview"]
        app.launch()
        let restored = card("f5_a")
        XCTAssertEqual(restored.identifier, original)
        XCTAssertFalse(card("b2_other").isEnabled)
        if !restored.isHittable || restored.frame.maxY > app.frame.maxY - 100 {
            app.scrollViews.firstMatch.swipeUp()
        }
        capture(app, "HomeSourceMixed")
        restored.tap()
        XCTAssertTrue(app.buttons["browse.read"].firstMatch.waitForExistence(timeout: 12), app.debugDescription)
    }

    func testDetailTagOpensTheSourcesCategoryWithItsSortOrder() {
        let app = launch(["-browseReview"], isolated: true)
        tab(app, "explore", "发现")
        func control(_ id: String) -> XCUIElement {
            app.descendants(matching: .any).matching(identifier: id).firstMatch
        }
        let book = control("browse.book.f5_a.007")
        XCTAssertTrue(book.waitForExistence(timeout: 12), app.debugDescription)
        if !book.isHittable { app.swipeUp() }
        book.tap()
        let tag = control("browse.detail.tag.0")
        XCTAssertTrue(tag.waitForExistence(timeout: 12), app.debugDescription)
        if !tag.isHittable { app.swipeUp() }
        tag.tap()
        // A plain search for 冒险 starts with 风眼. The source requests reverse category order.
        let next = control("browse.book.f5_a.卷/二")
        XCTAssertTrue(next.waitForExistence(timeout: 12), app.debugDescription)
        XCTAssertTrue(control("browse.more.f5_a").waitForExistence(timeout: 5))
    }

    func testOpenSourceByNumber() {
        let app = launch(["-browseReview"], isolated: true)
        tab(app, "search", "搜索")
        let online = app.buttons["browse.search"].firstMatch
        XCTAssertTrue(online.waitForExistence(timeout: 8))
        online.tap()
        let query = app.textFields["browse.query"].firstMatch
        XCTAssertTrue(query.waitForExistence(timeout: 12))
        query.tap()
        query.typeText("007\n")
        let result = app.descendants(matching: .any).matching(identifier: "browse.direct.f5_a").firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 12), app.debugDescription)
        result.tap()
        XCTAssertTrue(app.buttons["browse.read"].firstMatch.waitForExistence(timeout: 12))
        let title = app.descendants(matching: .any).matching(identifier: "browse.detail.title.f5_a.007").firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 5))
    }

    func testBrowseAndResumeAcrossVolumes() {
        let app = launch(["-browseReview"], isolated: true)
        func tap(_ id: String) {
            let item = app.descendants(matching: .any).matching(identifier: id).firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 12), id)
            if !item.isHittable {
                if id == "quick.history" { app.swipeDown() } else { app.swipeUp() }
            }
            if id == "browse.next" {
                XCTAssertGreaterThanOrEqual(item.frame.width, 44, "Next page target is too narrow")
                XCTAssertGreaterThanOrEqual(item.frame.height, 44, "Next page target is too short")
            }
            item.tap()
        }
        func checkPage(_ volume: String, _ page: Int) {
            let image = app.images["browse.page"].firstMatch
            let ready = NSPredicate(format: "exists == true AND label CONTAINS %@ AND label CONTAINS %@",
                                    volume, "第 " + String(page) + " / 2 页")
            let wait = XCTNSPredicateExpectation(predicate: ready, object: image)
            XCTAssertEqual(XCTWaiter.wait(for: [wait], timeout: 12), .completed, image.debugDescription)
        }
        func openBook() {
            tab(app, "explore", "发现")
            tap("browse.book.f5_a.007")
            tap("browse.read")
        }
        openBook()
        checkPage("上卷", 1)
        tap("browse.next")
        checkPage("上卷", 2)
        XCTAssertFalse(app.buttons["browse.next"].firstMatch.isEnabled)
        tap("browse.position")
        tap("browse.choose.1")
        checkPage("下卷", 1)
        XCTAssertFalse(app.buttons["browse.previous"].firstMatch.isEnabled)
        tap("browse.next")
        checkPage("下卷", 2)
        capture(app, "OnlinePage")
        tap("browse.close")
        XCTAssertTrue(app.buttons["browse.read"].firstMatch.waitForExistence(timeout: 5))
        capture(app, "OnlineDetail")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["home.settings"].firstMatch.waitForExistence(timeout: 10))
        tap("home.resume")
        checkPage("下卷", 2)
        capture(app, "OnlineReopened")
        tap("browse.position")
        tap("browse.choose.0")
        checkPage("上卷", 2)
        tap("browse.close")
        tap("quick.history")
        let entry = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "history.")).firstMatch
        XCTAssertTrue(entry.waitForExistence(timeout: 10))
        entry.tap()
        checkPage("上卷", 2)
        tap("browse.close")
        openBook()
        checkPage("上卷", 2)
    }

    private func addToDefaultFolder(_ app: XCUIApplication) {
        let favorite = app.buttons["saved.favorite"].firstMatch
        XCTAssertTrue(favorite.waitForExistence(timeout: 10), app.debugDescription)
        if !favorite.isHittable { app.swipeUp() }
        XCTAssertTrue(favorite.isHittable)
        XCTAssertGreaterThanOrEqual(favorite.frame.height, 44)
        favorite.tap()
        // A confirmation dialog can expose just its action labels.
        let folder = app.buttons.matching(NSPredicate(
            format: "identifier == %@ OR label == %@", "saved.add.默认收藏", "加入默认收藏")).firstMatch
        XCTAssertTrue(folder.waitForExistence(timeout: 10), app.debugDescription)
        folder.tap()
        let saved = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label CONTAINS %@", "默认收藏"),
                                               object: favorite)
        XCTAssertEqual(XCTWaiter.wait(for: [saved], timeout: 12), .completed, app.debugDescription)
    }

    func testOfflineDownloadsAndPictureAfterRestart() {
        // Multiple launches and accessibility snapshots on slow hosted iPads.
        executionTimeAllowance = 300
        let app = launch(["-browseReview"], isolated: true)
        func element(_ id: String) -> XCUIElement {
            app.descendants(matching: .any).matching(identifier: id).firstMatch
        }
        func tap(_ id: String) {
            let target = element(id)
            if !target.waitForExistence(timeout: 5) || !target.isHittable { app.swipeUp() }
            XCTAssertTrue(target.waitForExistence(timeout: 12), id)
            target.tap()
        }
        func checkPage(_ number: Int) {
            let image = app.images["browse.page"].firstMatch
            let valid = NSPredicate(format: "exists == true AND label CONTAINS %@ AND label CONTAINS %@",
                                    "下卷", "第 " + String(number) + " / 2 页")
            let wait = XCTNSPredicateExpectation(predicate: valid, object: image)
            XCTAssertEqual(XCTWaiter.wait(for: [wait], timeout: 12), .completed, image.debugDescription)
        }

        tab(app, "explore", "发现")
        tap("browse.book.f5_a.007")
        addToDefaultFolder(app)
        tap("saved.download")
        XCTAssertTrue(element("download.format").waitForExistence(timeout: 12), app.debugDescription)
        tap("download.all")
        tap("download.confirm")
        XCTAssertTrue(element("browse.read").waitForExistence(timeout: 10))
        tab(app, "favorites", "收藏")
        tap("saved.downloads")
        let chapter = "download.read.f5_a.007.e/2"
        XCTAssertTrue(element(chapter).waitForExistence(timeout: 15))
        capture(app, "Downloaded")
        tap("download.clearCache")
        app.terminate()
        app.launchArguments.append("-offlineReview")
        app.launch()
        XCTAssertTrue(element("home.settings").waitForExistence(timeout: 10))
        tab(app, "favorites", "收藏")
        tap("saved.downloads")
        tap(chapter)
        checkPage(1)
        tap("browse.next")
        checkPage(2)
        tap("picture.save")
        XCTAssertTrue(element("picture.remove").waitForExistence(timeout: 10))
        capture(app, "OfflinePage")
        tap("browse.previous")
        checkPage(1)
        tap("browse.close")
        tab(app, "home", "首页")
        tap("quick.pictures")
        tap("picture.read.f5_a.007")
        checkPage(2)
        capture(app, "OfflinePicture")
        app.terminate()
        app.launch()
        XCTAssertTrue(element("home.settings").waitForExistence(timeout: 10))
        tap("home.resume")
        checkPage(2)
    }

    #if C6_LIVE
    // Opt-in only. Compiled without HomeSamples, in the built-in-source channel.
    func testPublicSourceContinuity() {
        let app = launch(isolated: true)
        func item(_ id: String) -> XCUIElement {
            app.descendants(matching: .any).matching(identifier: id).firstMatch
        }
        // Exercise the same recovery as a reader on a slow connection. Retry
        // only a visible source error, never a failed state assertion.
        func waitForSource(_ target: XCUIElement) {
            for _ in 0..<2 {
                if target.waitForExistence(timeout: 20) { return }
                let retry = app.buttons["browse.retry.xkcd"].firstMatch
                guard retry.exists && retry.isHittable else { break }
                retry.tap()
            }
            XCTAssertTrue(target.waitForExistence(timeout: 20), app.debugDescription)
        }
        func tap(_ id: String, online: Bool = false) {
            let target = item(id)
            if online { waitForSource(target) }
            for _ in 0..<3 {
                if target.waitForExistence(timeout: 4) && target.isHittable { break }
                app.swipeUp()
            }
            XCTAssertTrue(target.exists, id + "\n" + app.debugDescription)
            target.tap()
        }
        func first(_ prefix: String) -> XCUIElement {
            let button = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix)).firstMatch
            XCTAssertTrue(button.waitForExistence(timeout: 24), prefix + "\n" + app.debugDescription)
            return button
        }
        func relaunch() {
            app.terminate()
            app.launch()
            XCTAssertTrue(item("home.settings").waitForExistence(timeout: 12))
        }
        func page(_ name: String, online: Bool = false) {
            let image = app.images["browse.page"].firstMatch
            if online { waitForSource(image) }
            else { XCTAssertTrue(image.waitForExistence(timeout: 24), name + "\n" + app.debugDescription) }
            XCTAssertTrue(image.label.contains("1 / 1"), image.label)
            capture(app, name)
            tap("browse.close")
        }
        func setOffline(_ value: Bool) {
            tap("home.settings")
            tap("preferences.network")
            let toggle = app.switches["preferences.offline"].firstMatch
            XCTAssertTrue(toggle.waitForExistence(timeout: 12))
            XCTAssertEqual(toggle.value as? String, value ? "0" : "1")
            tapSwitch(toggle, in: app)
            let expected = NSPredicate(format: "value == %@ AND enabled == true", value ? "1" : "0")
            let done = XCTNSPredicateExpectation(predicate: expected, object: toggle)
            XCTAssertEqual(XCTWaiter.wait(for: [done], timeout: 10), .completed)
            relaunch()
        }
        tab(app, "explore", "发现")
        tap("link.sources")
        tap("source.add")
        tap("source.xkcd")
        tap("source.confirm")
        _ = first("source.detail.")
        relaunch()
        tab(app, "search", "搜索")
        tap("browse.search")
        let query = app.textFields["browse.query"].firstMatch
        XCTAssertTrue(query.waitForExistence(timeout: 12))
        query.tap()
        query.typeText("614\n")
        tap("browse.book.xkcd.614", online: true)
        tap("browse.read", online: true)
        page("PublicOnline", online: true)
        addToDefaultFolder(app)
        tap("saved.download")
        // This issue has only one chapter. DownloadSelection checks it on
        // appearance, so tapping Select All would deselect it.
        let confirm = item("download.confirm")
        XCTAssertTrue(confirm.waitForExistence(timeout: 12), app.debugDescription)
        let selected = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == true"), object: confirm)
        XCTAssertEqual(XCTWaiter.wait(for: [selected], timeout: 12), .completed, app.debugDescription)
        tap("download.confirm")
        XCTAssertTrue(item("download.confirm").waitForNonExistence(timeout: 12))
        relaunch()
        tab(app, "favorites", "收藏")
        XCTAssertTrue(item("saved.book.xkcd.614").waitForExistence(timeout: 12))
        tap("saved.downloads")
        _ = first("download.read.xkcd.614.")
        tap("download.clearCache")
        tab(app, "home", "首页")
        setOffline(true)
        tab(app, "favorites", "收藏")
        tap("saved.book.xkcd.614")
        page("PublicOfflineFavorite")
        tab(app, "home", "首页")
        tap("quick.local")
        tap("link.downloads")
        first("download.read.xkcd.614.").tap()
        page("PublicOfflineLibrary")
        relaunch()
        setOffline(false)
        tab(app, "favorites", "收藏")
        tap("saved.book.xkcd.614")
        let resume = item("browse.read")
        waitForSource(resume)
        XCTAssertTrue(resume.label.contains("继续阅读"), resume.label)
        resume.tap()
        page("PublicReconnected", online: true)
    }
    #endif

    func testInstallBuiltinWithoutNetwork() {
        let app = launch(isolated: true)
        tab(app, "explore", "发现")
        func press(_ id: String) {
            let button = app.buttons[id].firstMatch
            XCTAssertTrue(button.waitForExistence(timeout: 8), id)
            button.tap()
        }
        press("link.sources")
        press("source.add")
        press("source.xkcd")
        press("source.confirm")
        let installed = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'source.detail.'")).firstMatch
        XCTAssertTrue(installed.waitForExistence(timeout: 8), app.debugDescription)
        installed.tap()
        XCTAssertTrue(app.switches["source.enable"].firstMatch.waitForExistence(timeout: 5))
        capture(app, "Source")
    }

    func testSearchAndBackgroundReturn() {
        let app = launch()
        tab(app, "explore", "发现")
        XCTAssertTrue(app.buttons["link.sources"].firstMatch.waitForExistence(timeout: 5))
        tab(app, "search", "搜索")
        let field = app.searchFields.firstMatch
        if !field.exists { app.swipeDown() }
        XCTAssertTrue(field.waitForExistence(timeout: 5), app.debugDescription)
        field.tap()
        field.typeText("abc")
        XCTAssertTrue(app.staticTexts["没有找到漫画"].waitForExistence(timeout: 5))
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 6) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "abc")
        capture(app, "Search")
    }

    func testLargeCatalogKeepsLastBookVisible() {
        let app = launch(["-navigationDemo", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
        tab(app, "explore", "发现")
        let last = app.buttons["work.source_b.11"].firstMatch
        func aboveControls() -> Bool {
            let bar = app.tabBars.firstMatch
            let bottom = bar.exists ? bar.frame.minY : app.frame.maxY
            return last.exists && last.isHittable && last.frame.maxY <= bottom
        }
        for _ in 0..<6 {
            if aboveControls() { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        XCTAssertTrue(aboveControls(), app.debugDescription)
        capture(app, "CatalogEnd")
        tab(app, "favorites", "收藏")
        XCTAssertTrue(app.staticTexts["还没有收藏"].waitForExistence(timeout: 5))
        tab(app, "explore", "发现")
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        XCTAssertTrue(aboveControls(), app.debugDescription)
        last.tap()
        XCTAssertTrue(app.staticTexts["work.title"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["work.origin"].label, "漫画源 B")
    }

    func testIndependentTabsAndReader() {
        let app = launch(["-navigationDemo"])
        tab(app, "categories", "分类")
        app.buttons["category.漫画源 B"].firstMatch.tap()
        let target = app.buttons["work.source_b.42"]
        XCTAssertTrue(target.waitForExistence(timeout: 5))
        let field = app.searchFields.firstMatch
        if !field.exists { app.swipeDown() }
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("山")
        XCTAssertFalse(app.buttons["work.source_b.66"].exists)
        target.tap()
        let name = app.staticTexts["work.title"]
        XCTAssertTrue(name.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertEqual(name.label, "山间来信")
        app.buttons["work.favorite"].tap()
        tab(app, "favorites", "收藏")
        XCTAssertTrue(target.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertFalse(name.exists)
        capture(app, "Favorites")
        tab(app, "categories", "分类")
        XCTAssertTrue(name.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertEqual(name.label, "山间来信")
        capture(app, "Detail")
        app.buttons["work.open"].tap()
        XCTAssertTrue(app.buttons["reader.close"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.tabBars.firstMatch.isHittable)
        app.buttons["reader.close"].tap()
        XCTAssertTrue(name.waitForExistence(timeout: 5), app.debugDescription)
        app.navigationBars["作品详情"].buttons.firstMatch.tap()
        XCTAssertTrue(target.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "山")
        capture(app, "Filter")
    }
}
