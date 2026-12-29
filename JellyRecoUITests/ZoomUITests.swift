import XCTest

/// Zooming the picture (pinch, Fill) must leave subtitles alone: same place on the screen, same size.
/// On a 21:9 film they slid down and grew with the picture; on a 16:9 one they were off the screen during the pinch.
final class ZoomUITests: XCTestCase {
    private struct Box { var x0 = 0.0, y0 = 0.0, x1 = 0.0, y1 = 0.0 }

    override func setUp() { continueAfterFailure = true }

    private func box(_ text: Substring) -> Box? {
        let n = text.split(separator: ",").compactMap { Double($0) }
        return n.count == 4 ? Box(x0: n[0], y0: n[1], x1: n[2], y1: n[3]) : nil
    }

    func testSubtitlesStayInPlaceWhileZooming() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let folder = base.replacingOccurrences(of: "/render", with: "/render_zoom")
        for file in ["zoom_pgs_219.mkv", "zoom_pgs_169.mkv", "zoom_text_219.mkv", "zoom_text_169.mkv"] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "zoom"
            app.launchEnvironment["JELLYRECO_SAMPLE"] = "\(folder)/\(file)"
            app.launch()
            let state = app.staticTexts["zoom-state"]
            wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 70)
            let label = state.label
            print("RESULT zoom \(file): \(label)")
            app.terminate()
            var boxes: [String: (sub: Box, video: Box)] = [:]
            for part in label.split(separator: " ") {
                let pair = part.split(separator: "=", maxSplits: 1)
                guard pair.count == 2 else { continue }
                let both = pair[1].split(separator: "/")
                if both.count == 3, let sub = box(both[0]), let video = box(both[1]) { boxes[String(pair[0])] = (sub, video) }
            }
            guard let fit = boxes["fit"] else { XCTFail("\(file): no subtitle in Fit. \(label)"); continue }
            for step in ["pinch", "wide", "fill", "back"] {
                guard let now = boxes[step] else { XCTFail("\(file): no subtitle after \(step). \(label)"); continue }
                XCTAssertEqual(now.sub.y1, fit.sub.y1, accuracy: 1.5, "\(file), \(step): the line moved")
                XCTAssertEqual(now.sub.x0, fit.sub.x0, accuracy: 1.5, "\(file), \(step): the line moved sideways")
                XCTAssertEqual(now.sub.x1 - now.sub.x0, fit.sub.x1 - fit.sub.x0, accuracy: 2.5, "\(file), \(step): the line changed its size")
                // The picture itself has to zoom, or this shows nothing.
                if step != "back" {
                    XCTAssertGreaterThan(now.video.x1 - now.video.x0, (fit.video.x1 - fit.video.x0) * 1.04, "\(file), \(step): the picture didn't zoom")
                }
            }
            // The phone turned to portrait: a smaller picture, the line in it, in the middle and in proportion.
            if let now = boxes["turned"] {
                let scale = (now.video.x1 - now.video.x0) / (fit.video.x1 - fit.video.x0)
                XCTAssertLessThan(scale, 0.8, "\(file): the screen didn't turn")
                XCTAssertGreaterThan(now.sub.y0, now.video.y0, "\(file), turned: the line is above the picture")
                XCTAssertLessThanOrEqual(now.sub.y1, now.video.y1, "\(file), turned: the line is below the picture")
                XCTAssertEqual(now.sub.x0 + now.sub.x1, now.video.x0 + now.video.x1, accuracy: 6, "\(file), turned: not in the middle")
                XCTAssertEqual((now.sub.x1 - now.sub.x0) / (now.sub.y1 - now.sub.y0), (fit.sub.x1 - fit.sub.x0) / (fit.sub.y1 - fit.sub.y0),
                               accuracy: 0.15 * (fit.sub.x1 - fit.sub.x0) / (fit.sub.y1 - fit.sub.y0), "\(file), turned: the line is squeezed")
            } else { XCTFail("\(file): no subtitle after turning. \(label)") }
            if let moved = label.range(of: #"moved=(\d+)"#, options: .regularExpression).flatMap({ Int(label[$0].dropFirst(6)) }) {
                XCTAssertLessThanOrEqual(moved, 2, "\(file): the line moved while the picture eased into Fill")
            }
        }
    }
}
