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
        app.buttons["work.open"].firstMatch.tap()
        return app
    }

    private func check(_ app: XCUIApplication, page: Int, name: String) {
        let image = app.images["comic.page.\(page)"].firstMatch
        XCTAssertTrue(image.waitForExistence(timeout: 12))
        XCTAssertEqual(image.label, "卷二 · 第10话 · 第 \(page - 2) / 2 页")
        let proof = XCTAttachment(screenshot: app.screenshot())
        proof.name = name
        proof.lifetime = .keepAlways
        add(proof)
    }

    private func finish(_ app: XCUIApplication) {
        app.buttons["reader.close"].firstMatch.tap()
        XCTAssertTrue(app.buttons["work.open"].firstMatch.waitForExistence(timeout: 8))
        app.terminate()
    }

    func testPrevious() throws {
        let app = try open(first: true)
        for index in 1...2 {
            XCTAssertTrue(app.images["comic.page.\(index)"].firstMatch.waitForExistence(timeout: 10))
            app.buttons["comic.next"].firstMatch.tap()
        }
        check(app, page: 3, name: "Upgrade-Previous")
        finish(app)
    }

    func testCurrent() throws {
        let app = try open()
        check(app, page: 3, name: "Upgrade-Current")
        app.buttons["comic.next"].firstMatch.tap()
        check(app, page: 4, name: "Upgrade-Advanced")
        finish(app)
    }

    func testRollback() throws {
        let app = try open()
        check(app, page: 4, name: "Upgrade-Rollback")
        finish(app)
    }
}
