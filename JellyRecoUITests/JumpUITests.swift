import XCTest

/// Some films mark frames as not needed although others need them. mpv skipped those on an exact jump, and the picture
/// stood still until the next keyframe. And after leaving the app, a jump while paused used the decoder iOS had ended.
final class JumpUITests: XCTestCase {
    func testPictureIsBackAtOnceAfterAJump() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "jump"
        app.launchEnvironment["JELLYRECO_SAMPLE"] = base.replacingOccurrences(of: "/render", with: "/render_jump") + "/marked.mkv"
        app.launch()
        let state = app.staticTexts["jump-state"]
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'LEAVE' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 90)
        XCUIDevice.shared.press(.home)
        sleep(4)
        app.activate()
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY'"), evaluatedWith: state)], timeout: 60)
        let label = state.label
        print("RESULT jump: \(label)")
        XCTAssertTrue(label.contains("missing=0 later=0"), "the decoder missed frames after a jump. \(label)")
        XCTAssertTrue(label.contains("renewed=true"), "a jump after leaving the app used the old decoder. \(label)")
        XCTAssertTrue(label.contains("at=26"), "the jump didn't get there. \(label)")
    }
}
