import XCTest

/// AirPlay sent only the sound: iOS hands video over from Apple's own player only, and the file was one that can't play.
/// Now the server's stream takes over. (The simulator has no TV to send to: this checks everything up to that.)
final class AirPlayUITests: XCTestCase {
    func testStreamTakesOverAndGivesBack() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let folder = base.replacingOccurrences(of: "/render", with: "/render_airplay")
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "airplay"
        app.launchEnvironment["JELLYRECO_SAMPLE"] = folder + "/film.mkv"
        app.launchEnvironment["JELLYRECO_STREAM"] = folder + "/master.m3u8"
        app.launch()
        let state = app.staticTexts["airplay-state"]
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'CARD' OR label BEGINSWITH 'FAIL' OR label BEGINSWITH 'READY'"), evaluatedWith: state)], timeout: 120)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "airplay-card"; shot.lifetime = .keepAlways; add(shot)
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 60)
        let label = state.label
        print("RESULT airplay: \(label)")
        for part in ["on=true", "playing=true", "follows=true", "sub=en", "jump=true", "back=true"] {
            XCTAssertTrue(label.contains(part), "\(part) expected. \(label)")
        }
    }
}
