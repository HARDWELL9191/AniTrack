import XCTest

/// Every kind of subtitle keeps the same gap to the lowest part of the video that's on screen, on every shape of film, in
/// Fit and in Fill, and the same size: a wide film takes them down with it, on 16:9 they stay and are never cut off.
final class ZoomUITests: XCTestCase {
    private struct Box { var x0 = 0.0, y0 = 0.0, x1 = 0.0, y1 = 0.0 }

    override func setUp() { continueAfterFailure = true }

    private func box(_ text: Substring) -> Box? {
        let n = text.split(separator: ",").compactMap { Double($0) }
        return n.count == 4 ? Box(x0: n[0], y0: n[1], x1: n[2], y1: n[3]) : nil
    }

    /// Lines coming and going, styled, plain and pictures: the layer they're on never changes its size, so they never jump.
    func testSubtitlesNeverJumpBetweenLines() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let folder = base.replacingOccurrences(of: "/render", with: "/render_zoom")
        for kind in ["ass", "srt", "sup"] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "zoom"
            app.launchEnvironment["JELLYRECO_SAMPLE"] = "\(folder)/zoom_again_\(kind).mkv"
            app.launchEnvironment["JELLYRECO_AGAIN"] = "1"
            app.launch()
            let state = app.staticTexts["zoom-state"]
            wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 120)
            print("RESULT again \(kind): \(state.label)")
            XCTAssertTrue(state.label.hasPrefix("READY lines=many sizes=1 places=1 "), "\(kind): \(state.label)")
            app.terminate()
        }
    }

    func testSubtitlesStayInPlaceInFill() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let folder = base.replacingOccurrences(of: "/render", with: "/render_zoom")
        var gaps: [(String, Double)] = []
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
            // How far the line is above the lowest part of the picture that's on screen (the phone's height, each way up).
            let screen = label.split(separator: " ").first { $0.hasPrefix("screen=") }.flatMap { box($0.dropFirst(7)) } ?? Box()
            func gap(_ b: (sub: Box, video: Box), upright: Bool) -> Double {
                min(b.video.y1, upright ? screen.x1 : screen.y1) - b.sub.y1
            }
            if let fit = boxes["fit"] { gaps.append((file, gap(fit, upright: false))) }
            // (Fit in one position of the phone, then what has to look the same there.)
            for (first, steps) in [("fit", ["fill", "back"]), ("tallfit", ["tallfill"])] {
                guard let fit = boxes[first] else { XCTFail("\(file): no subtitle in \(first). \(label)"); continue }
                XCTAssertGreaterThan(fit.sub.y0, (fit.video.y0 + fit.video.y1) / 2, "\(file), \(first): not in the lower half")
                XCTAssertLessThanOrEqual(fit.sub.y1, fit.video.y1, "\(file), \(first): below the picture")
                for step in steps {
                    guard let now = boxes[step] else { XCTFail("\(file): no subtitle in \(step). \(label)"); continue }
                    XCTAssertEqual(gap(now, upright: first == "tallfit"), gap(fit, upright: first == "tallfit"), accuracy: 3, "\(file), \(step): not the same gap to the bottom of the video")
                    XCTAssertEqual(now.sub.x0, fit.sub.x0, accuracy: 3, "\(file), \(step): the line moved sideways")
                    XCTAssertEqual(now.sub.x1 - now.sub.x0, fit.sub.x1 - fit.sub.x0, accuracy: 4, "\(file), \(step): the line changed its size")
                    // The picture itself has to zoom, or this shows nothing.
                    if step != "back" {
                        XCTAssertGreaterThan(now.video.x1 - now.video.x0, (fit.video.x1 - fit.video.x0) * 1.04, "\(file), \(step): the picture didn't zoom")
                    }
                }
            }
        }
        print("RESULT gaps " + gaps.map { "\($0.0) \($0.1)" }.joined(separator: ", "))
        XCTAssertEqual(gaps.count, 9)
        XCTAssertLessThanOrEqual((gaps.map(\.1).max() ?? 99) - (gaps.map(\.1).min() ?? 0), 4, "the formats don't sit at the same height")
        XCTAssertGreaterThan(gaps.map(\.1).min() ?? 0, 6, "too close to the edge")
    }

    /// The first switch after starting a film (once it didn't get there), eight fresh starts.
    func testPictureInPictureRightAfterTheStart() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        for i in 1...8 {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "zoom"
            app.launchEnvironment["JELLYRECO_SAMPLE"] = base.replacingOccurrences(of: "/render", with: "/render_zoom") + "/zoom_text_hdr.mkv"
            app.launchEnvironment["JELLYRECO_PIP"] = "draw"
            app.launch()
            let state = app.staticTexts["zoom-state"]
            wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 180)
            let label = state.label
            print("RESULT pipstart \(i): \(label)")
            app.terminate()
            for part in ["small:picture", "after:layer", "missed=0"] { XCTAssertTrue(label.contains(part), "start \(i): \(part) expected. \(label)") }
        }
    }

    /// Picture in picture shows every kind of subtitle too, HDR films included (the simulator can't show Dolby Vision): whole, in the lower part of the picture.
    func testPictureInPictureHasTheSubtitles() throws {
        guard let base = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLES_URL"] else { throw XCTSkip("JELLYRECO_SAMPLES_URL not set") }
        let folder = base.replacingOccurrences(of: "/render", with: "/render_zoom")
        for file in ["zoom_text_169.mkv", "zoom_pgs_169.mkv", "zoom_ass_169.mkv", "zoom_text_219.mkv", "zoom_text_hdr.mkv", "zoom_pgs_hdr.mkv", "zoom_text_hdr.mkv software", "zoom_pgs_hdr.mkv software"] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "zoom"
            app.launchEnvironment["JELLYRECO_SAMPLE"] = "\(folder)/\(file.split(separator: " ")[0])"
            app.launchEnvironment["JELLYRECO_SOFTWARE"] = file.hasSuffix("software") ? "1" : "0"
            app.launchEnvironment["JELLYRECO_PIP"] = "draw"
            app.launch()
            let state = app.staticTexts["zoom-state"]
            wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)], timeout: 180)
            let label = state.label
            print("RESULT pip \(file): \(label)")
            app.terminate()
            for part in ["full:layer", "small:picture", "after:layer", "missed=0"] { XCTAssertTrue(label.contains(part), "\(file): \(part) expected. \(label)") }
            for step in ["full", "small", "jumped", "paused", "fullagain"] {
                let both = label.split(separator: " ").first { $0.hasPrefix(step + "=") }?.dropFirst(step.count + 1).split(separator: "/") ?? []
                guard both.count == 2, let sub = box(both[0]), let video = box(both[1]) else { XCTFail("\(file): no subtitle in \(step). \(label)"); continue }
                let high = video.y1 - video.y0
                XCTAssertGreaterThan(sub.y0, video.y0 + high / 2, "\(file), \(step): not in the lower half")
                XCTAssertGreaterThan(video.y1 - sub.y1, high * 0.008, "\(file), \(step): at the very edge or cut off")
                XCTAssertGreaterThan(sub.y1 - sub.y0, high * 0.025, "\(file), \(step): too small")
                XCTAssertGreaterThan(sub.x1 - sub.x0, (video.x1 - video.x0) * 0.1, "\(file), \(step): not the whole line")
            }
        }
    }
}
