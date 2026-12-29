import XCTest

/// Fill must leave subtitles alone: the same place on the screen and the same size as in Fit.
/// On a 21:9 film they slid down and grew with the picture; plain text went a bit lower on 16:9 too.
final class ZoomUITests: XCTestCase {
    private struct Box { var x0 = 0.0, y0 = 0.0, x1 = 0.0, y1 = 0.0 }

    override func setUp() { continueAfterFailure = true }

    private func box(_ text: Substring) -> Box? {
        let n = text.split(separator: ",").compactMap { Double($0) }
        return n.count == 4 ? Box(x0: n[0], y0: n[1], x1: n[2], y1: n[3]) : nil
    }

    func testSubtitlesStayInPlaceInFill() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let folder = base.replacingOccurrences(of: "/render", with: "/render_zoom")
        var heights: [(name: String, fit: Double, up: Double)] = []
        for (file, pip, seek) in [("zoom_pgs_219.mkv", false, false), ("zoom_pgs_169.mkv", false, false), ("zoom_text_219.mkv", false, false),
                                  ("zoom_pgs_219.mkv", false, true), ("zoom_pgs_219.mkv", true, true), ("zoom_text_169.mkv", true, true),
                                  ("zoom_ass_169.mkv", false, false), ("zoom_ass_169.mkv", true, false), ("zoom_dvd_169.mkv", false, false)] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "zoom"
            app.launchEnvironment["JELLYRECO_SAMPLE"] = "\(folder)/\(file)"
            app.launchEnvironment["JELLYRECO_PIP"] = pip ? "1" : "0"
            app.launchEnvironment["JELLYRECO_SEEK"] = seek ? "1" : "0"
            app.launch()
            let state = app.staticTexts["zoom-state"]
            wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 180)
            let label = state.label
            print("RESULT zoom \(file) pip=\(pip) seek=\(seek): \(label)")
            app.terminate()
            XCTAssertTrue(label.contains("stuck=0"), "\(file): a half-done change stayed on the screen. \(label)")
            var boxes: [String: (sub: Box, video: Box)] = [:]
            for part in label.split(separator: " ") {
                let pair = part.split(separator: "=", maxSplits: 1)
                guard pair.count == 2 else { continue }
                let both = pair[1].split(separator: "/")
                if both.count == 2, let sub = box(both[0]), let video = box(both[1]) { boxes[String(pair[0])] = (sub, video) }
            }
            if let fit = boxes["fit"], let up = boxes["up"] { heights.append((file, fit.sub.y1, up.sub.y1)) } else { XCTFail("\(file): no height. \(label)") }
            // (Fit in one position of the phone, then what has to look the same there.)
            for (first, steps) in [("fit", ["fill", "back"]), ("tallfit", ["tallfill"])] {
                guard let fit = boxes[first] else { XCTFail("\(file): no subtitle in \(first). \(label)"); continue }
                XCTAssertGreaterThan(fit.sub.y0, (fit.video.y0 + fit.video.y1) / 2, "\(file), \(first): not in the lower half")
                XCTAssertLessThanOrEqual(fit.sub.y1, fit.video.y1, "\(file), \(first): below the picture")
                for step in steps {
                    guard let now = boxes[step] else { XCTFail("\(file): no subtitle in \(step). \(label)"); continue }
                    XCTAssertEqual(now.sub.y1, fit.sub.y1, accuracy: 3, "\(file), \(step): the line moved")
                    XCTAssertEqual(now.sub.x0, fit.sub.x0, accuracy: 3, "\(file), \(step): the line moved sideways")
                    XCTAssertEqual(now.sub.x1 - now.sub.x0, fit.sub.x1 - fit.sub.x0, accuracy: 4, "\(file), \(step): the line changed its size")
                    // The picture itself has to zoom, or this shows nothing.
                    if step != "back" {
                        XCTAssertGreaterThan(now.video.x1 - now.video.x0, (fit.video.x1 - fit.video.x0) * 1.04, "\(file), \(step): the picture didn't zoom")
                    }
                }
            }
        }
        // Every kind of subtitle at one height, on every film shape, and the position setting moves all of them alike.
        print("RESULT heights " + heights.map { "\($0.name) \($0.fit) up \($0.up)" }.joined(separator: ", "))
        let fits = heights.map(\.fit), ups = heights.map(\.up)
        XCTAssertLessThanOrEqual((fits.max() ?? 0) - (fits.min() ?? 99), 3, "not all at the same height")
        XCTAssertLessThanOrEqual((ups.max() ?? 0) - (ups.min() ?? 99), 3, "not all at the same height once moved up")
        XCTAssertGreaterThan((fits.min() ?? 0) - (ups.max() ?? 0), 25, "the position setting doesn't move them")
    }
}
