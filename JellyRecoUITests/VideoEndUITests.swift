import XCTest

/// The screen stays on while a video plays, and may turn off when it's paused or has ended.
final class VideoEndUITests: XCTestCase {
    func testScreenAfterTheEnd() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "videoend"
        app.launchEnvironment["JELLYRECO_SAMPLE"] = "\(base)/render_pgs.mkv"
        app.launch()
        let state = app.staticTexts["end-state"]
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY'"), evaluatedWith: state)], timeout: 90)
        print("RESULT videoend \(state.label)")
        XCTAssertTrue(state.label.contains("playing=on paused=off ended=off state=ended"), state.label)
    }
}
