import XCTest

/// Compiled into the separate UI test bundle for each revision. Only the
/// first installation receives a copy of the comic. Later launches must find it.
@MainActor
final class ReaderUITests: XCTestCase {
    private func open(first: Bool = false) throws -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-freshScene"]
        app.launchEnvironment["REVENERA_ARCHIVE_TEST"] = "PROFILE_UUID"
        if first {
            let file = try XCTUnwrap(Bundle(for: ReaderUITests.self).url(forResource: "chapters", withExtension: "cbz"))
            app.launchEnvironment["REVENERA_ARCHIVE_DATA"] = try Data(contentsOf: file).base64EncodedString()
        }
        app.launch()
        let book = app.buttons["work.local.分卷.cbz"].firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 12))
        book.tap()
        let star = app.buttons["work.favorite"].firstMatch
        XCTAssertTrue(star.waitForExistence(timeout: 8))
        if first { star.tap() }
        let selected = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label CONTAINS '取消收藏'"), object: star)
        XCTAssertEqual(XCTWaiter.wait(for: [selected], timeout: 8), .completed)
        let read = app.buttons["work.open"].firstMatch
        XCTAssertTrue(read.waitForExistence(timeout: 8))
        print("UPGRADE before opening: " + read.label)
        read.tap()
        return app
    }

    private func check(_ app: XCUIApplication, page: Int, name: String) {
        let image = app.images["comic.page.\(page)"].firstMatch
        guard image.waitForExistence(timeout: 12) else {
            let current = app.images.matching(NSPredicate(format: "identifier BEGINSWITH 'comic.page.'"))
                .allElementsBoundByIndex.map { $0.identifier + " " + $0.label }
            let failure = XCTAttachment(screenshot: app.screenshot())
            failure.name = name + "-Failed"
            failure.lifetime = .keepAlways
            add(failure)
            XCTFail("\(name) expected page \(page), displayed \(current)")
            return
        }
        print("UPGRADE \(name) displayed \(image.identifier) \(image.label)")
        XCTAssertEqual(image.label, "卷二 · 第10话 · 第 \(page - 2) / 2 页")
        let proof = XCTAttachment(screenshot: app.screenshot())
        proof.name = name
        proof.lifetime = .keepAlways
        add(proof)
    }

    private func finish(_ app: XCUIApplication, page: Int) {
        app.buttons["reader.close"].firstMatch.tap()
        let expected = "继续阅读 · 卷二 · 第10话 · 第 \(page - 2) / 2 页"
        let resume = app.buttons.matching(identifier: "work.open")
        let saved = resume.matching(NSPredicate(format: "label == %@", expected)).firstMatch
        let matches = saved.waitForExistence(timeout: 8)
        let actual = resume.firstMatch.exists ? resume.firstMatch.label : "<missing>"
        print("UPGRADE after closing: " + actual)
        XCTAssertTrue(matches, "Expected \(expected), got \(actual)")
        app.terminate()
    }

    func testPrevious() throws {
        let app = try open(first: true)
        for index in 1...2 {
            XCTAssertTrue(app.images["comic.page.\(index)"].firstMatch.waitForExistence(timeout: 10))
            app.buttons["comic.next"].firstMatch.tap()
        }
        check(app, page: 3, name: "Upgrade-Previous")
        finish(app, page: 3)
    }

    func testCurrent() throws {
        let app = try open()
        check(app, page: 3, name: "Upgrade-Current")
        app.buttons["comic.next"].firstMatch.tap()
        check(app, page: 4, name: "Upgrade-Advanced")
        finish(app, page: 4)
        // Distinguish a missed write from a failure in the downgraded reader.
        let reopened = try open()
        check(reopened, page: 4, name: "Upgrade-Cold")
        finish(reopened, page: 4)
    }

    func testRollback() throws {
        let app = try open()
        check(app, page: 4, name: "Upgrade-Rollback")
        finish(app, page: 4)
    }
}
