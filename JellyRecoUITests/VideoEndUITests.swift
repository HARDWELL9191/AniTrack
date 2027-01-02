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

    /// The next episode plays, and after the last one the player closes: a special after it doesn't count.
    /// (First: skipping back from the end plays on.)
    func testPlayerClosesAfterTheLastEpisode() throws {
        guard let server = ProcessInfo.processInfo.environment["JELLYRECO_TRACKS_URL"] else { throw XCTSkip("JELLYRECO_TRACKS_URL not set") }
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "lastepisode"
        app.launchEnvironment["JELLYRECO_SERVER"] = server
        app.launch()
        let state = app.staticTexts["last-state"]
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 220)
        print("RESULT lastepisode \(state.label)")
        XCTAssertTrue(state.label.hasPrefix("READY back=true/playing/true queue=x2 closed=true played="), state.label)
        // (The list goes on from the tests before this one: its own are the last three. The special is x9.)
        XCTAssertTrue(state.label.hasSuffix("x1,x1,x2") && !state.label.contains("x9"), state.label)
    }

    /// Left with the controls hidden, and back in the app: they're there.
    func testControlsShowBackInTheApp() throws {
        guard let server = ProcessInfo.processInfo.environment["JELLYRECO_TRACKS_URL"] else { throw XCTSkip("JELLYRECO_TRACKS_URL not set") }
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "comeback"
        app.launchEnvironment["JELLYRECO_SERVER"] = server
        app.launch()
        let next = app.buttons["Next episode"]
        XCTAssertTrue(next.waitForExistence(timeout: 90), "the player didn't open")
        XCTAssertTrue(next.waitForNonExistence(timeout: 30), "the controls didn't hide")
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(next.waitForExistence(timeout: 3), "no controls back in the app")
        print("RESULT comeback controls are there")
    }
}
