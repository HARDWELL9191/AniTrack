import XCTest

/// A server with its own certificate: with its authority trusted on the iPhone, the app's requests, its
/// pictures and the player all work; without, all three refuse it and the app says why.
final class OwnCertificateUITests: XCTestCase {
    func testOwnCertificate() throws {
        guard ProcessInfo.processInfo.environment["JELLYRECO_HTTPS"] != nil else { throw XCTSkip("JELLYRECO_HTTPS not set") }
        for (port, trusted) in [(8766, true), (8767, false)] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "https"
            app.launchEnvironment["JELLYRECO_SAMPLE"] = "https://localhost:\(port)"
            app.launch()
            let state = app.staticTexts["https-state"]
            let done = expectation(for: NSPredicate(format: "label BEGINSWITH 'READY'"), evaluatedWith: state)
            wait(for: [done], timeout: 60)
            let label = state.label
            print("RESULT https trusted=\(trusted): \(label)")
            for part in ["requests", "pictures", "player"] {
                XCTAssertTrue(label.contains("\(part)=\(trusted ? "ok" : "refused")"), "\(part), trusted=\(trusted): \(label)")
            }
            if !trusted { XCTAssertTrue(label.contains("doesn't trust the certificate of localhost"), label) }
            app.terminate()
        }
    }
}
