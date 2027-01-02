import XCTest

/// Japanese is set in Jellyfin: each episode starts with it, with English when it isn't there and with the
/// file's default when neither is, also when the episode before had other tracks.
final class TrackChoiceUITests: XCTestCase {
    func testTracksFollowThroughTheEpisodes() throws {
        guard let server = ProcessInfo.processInfo.environment["JELLYRECO_TRACKS_URL"] else { throw XCTSkip("JELLYRECO_TRACKS_URL not set") }
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "tracks"
        app.launchEnvironment["JELLYRECO_SERVER"] = server
        app.launch()
        let state = app.staticTexts["tracks-state"]
        wait(for: [expectation(for: NSPredicate(format: "label BEGINSWITH 'READY'"), evaluatedWith: state)], timeout: 420)
        print("RESULT tracks \(state.label)")
        XCTAssertTrue(state.label.contains("e1=jpn/eng e2=jpn/eng e3=eng/eng e4=ger/eng"), state.label)
        // French and no subtitles chosen by hand in e4: they go on in e3.
        XCTAssertTrue(state.label.contains("byhand e3=fre/off"), state.label)
        // What the server is told at the start, and remembers.
        XCTAssertTrue(state.label.contains("told e1:2:3 e2:1:4 e3:2:3 e4:1:3 e3:1:-1"), state.label)
        // Up Next cancelled: the card is gone, and the next episode still starts at the end. Not with autoplay off.
        XCTAssertTrue(state.label.contains("cancelled card=true hidden=true then=e2"), state.label)
        XCTAssertTrue(state.label.contains("off card=false hidden=true then=e1"), state.label)
        // Credits that run to the end: one pop-up, no skip button, and when it's done the episode it offered plays.
        XCTAssertTrue(state.label.contains("usual=30 credits cards=1 offered=e2 skip=false early=true then=e2/true"), state.label)
        // Credits shorter than the countdown: it counts what's left.
        XCTAssertTrue(state.label.contains("short cards=1 offered=e2 skip=false early=false then=e2/true"), state.label)
        // More of the episode after the credits: a skip button for them, and one pop-up before the end.
        XCTAssertTrue(state.label.contains("scene cards=1 offered=e2 skip=true early=false then=e2/true"), state.label)
        // Watched before and stopped partway: it goes on from there, also with Play on the show.
        XCTAssertTrue(state.label.contains("again on=true over=true show=e1 next=e2"), state.label)
        // An episode on the Metal renderer: only that one, the next is back on Apple's video layer, with
        // the tracks picked by hand above (same account, same show).
        XCTAssertTrue(state.label.contains("renderer metal/true then=native/true e2=fre/off"), state.label)
    }
}
