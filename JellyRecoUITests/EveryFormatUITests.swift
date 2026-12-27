import XCTest

/// Every test file (HEVC, AV1, VP9, Dolby Vision, DTS, TrueHD, ASS…) with the player the app ships: the format
/// check on the Mac uses MPVUI's own build, which has older libraries.
final class EveryFormatUITests: XCTestCase {
    func testNativeLayer() throws { try play("native") }
    func testMetalRenderer() throws { try play("metal") }

    private func play(_ output: String) throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "formats"
        app.launchEnvironment["JELLYRECO_OUTPUT"] = output
        app.launchEnvironment["JELLYRECO_SAMPLE"] = base.replacingOccurrences(of: "/render", with: "")
        app.launch()
        let state = app.staticTexts["formats-state"]
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 240)
        print("RESULT formats \(output): \(state.label)")
        XCTAssertTrue(state.label.contains(" failed=0 "), state.label)
        XCTAssertTrue(state.label.contains("av1") && state.label.contains("dolbyvision"), state.label)
    }
}
