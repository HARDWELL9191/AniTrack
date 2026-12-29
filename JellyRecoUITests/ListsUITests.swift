import XCTest

/// Anime lists, Movie list and the AniReco pick card (screenshots for review).
final class ListsUITests: XCTestCase {
    override func setUp() { continueAfterFailure = true }

    /// AniList allows a number of requests per minute, and GitHub's Macs share it with others: when it doesn't
    /// answer, the test waits a minute and asks again. Any other failure stays one.
    private func launch(_ mode: String, textSize: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        if let textSize { app.launchArguments += ["-UIPreferredContentSizeCategoryName", textSize] }
        app.launchEnvironment["JELLYRECO_UITEST"] = mode
        let done = NSPredicate(format: "label == 'LISTS ready' OR label BEGINSWITH 'LISTS FAIL'")
        for attempt in 1...4 {
            app.launch()
            let state = app.staticTexts["lists-state"]
            XCTAssertTrue(state.waitForExistence(timeout: 30))
            expectation(for: done, evaluatedWith: state)
            waitForExpectations(timeout: 90)
            print("RESULT lists \(mode): \(state.label)")
            guard state.label.contains("AniList didn't answer"), attempt < 4 else { break }
            app.terminate()
            sleep(65)
        }
        sleep(3)
        return app
    }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    func testAnimeLists() {
        let app = launch("lists-anime")
        shot(app, "anime-lists")
        app.buttons["Lists"].firstMatch.tap()
        sleep(1)
        shot(app, "anime-lists-menu")
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Completed'")).firstMatch.tap()
        sleep(2)
        shot(app, "anime-lists-completed")
        app.buttons["Filter"].firstMatch.tap()
        sleep(1)
        shot(app, "anime-lists-filter")
        // Close the menu by tapping the title area, then let it animate away.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)).tap()
        sleep(2)
        app.buttons["Sort"].firstMatch.tap()
        sleep(2)
        shot(app, "anime-lists-sort")
    }

    /// Anime lists' filter shows how many anime each choice lists (Planning, with some on the server).
    func testAnimeListsCounts() {
        let app = launch("lists-anime")
        app.buttons["Lists"].firstMatch.tap()
        sleep(1)
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Planning'")).firstMatch.tap()
        sleep(2)
        shot(app, "anime-counts-planning")
        app.buttons["Filter"].firstMatch.tap()
        sleep(1)
        shot(app, "anime-counts-filter-menu")
        let notYet = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Not on server yet ('")).firstMatch
        XCTAssertTrue(notYet.waitForExistence(timeout: 5), "Filter choices show their counts")
        print("RESULT filter choice: \(notYet.label)")
        notYet.tap()
        sleep(2)
        shot(app, "anime-counts-not-on-server")
        let label = app.buttons["Filter"].firstMatch.label
        print("RESULT filter button: \(label)")
    }

    /// Finished on the server: Rated / Not rated on Completed, the Rate button, and rating them all at once.
    func testFinishedAndRating() {
        let app = launch("lists-finished")
        // Planned (the list it opens on) has no Rated / Not rated bar: only Completed does.
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Not rated ('")).firstMatch.exists, "Only Completed has the rating filter")
        shot(app, "finished-0-planned")
        app.buttons["Lists"].firstMatch.tap()
        sleep(1)
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Completed'")).firstMatch.tap()
        sleep(3)
        shot(app, "finished-1-completed")
        let unrated = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Not rated ('")).firstMatch
        XCTAssertTrue(unrated.waitForExistence(timeout: 5), "Completed has a Rated / Not rated filter")
        print("RESULT \(unrated.label)")
        unrated.tap()
        sleep(2)
        shot(app, "finished-2-not-rated")
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Rate ' AND NOT label BEGINSWITH 'Rate finished'")).firstMatch.tap()
        XCTAssertTrue(app.staticTexts["How did you like it?"].waitForExistence(timeout: 5), "Rate opens the rating")
        sleep(1)
        app.buttons["Skip"].firstMatch.tap()
        sleep(2)
        app.buttons["finish-one"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["How did you like it?"].waitForExistence(timeout: 5))
        sleep(2)
        shot(app, "finished-3-pop-up")
        app.buttons["Skip"].firstMatch.tap()
        sleep(2)
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Rate finished'")).firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Rate what you finished"].waitForExistence(timeout: 5))
        sleep(2)
        app.buttons["8"].firstMatch.tap()
        sleep(1)
        shot(app, "finished-4-rate-all")
        XCTAssertTrue(app.buttons["Mark 3 Completed"].exists, "The two planned ones and the one that isn't on AniList are included")
    }

    func testFinishedSetting() {
        let app = launch("lists-settings")
        XCTAssertTrue(app.switches["Mark finished anime as Completed"].waitForExistence(timeout: 5))
        shot(app, "finished-5-settings")
    }

    /// All seasons are one show on Not for me; undo from any season takes the whole show off.
    func testNotForMeIsTheWholeShow() {
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "one-show"
        app.launch()
        let state = app.staticTexts["one-show-state"]
        XCTAssertTrue(state.waitForExistence(timeout: 30))
        expectation(for: NSPredicate(format: "label BEGINSWITH 'READY' OR label BEGINSWITH 'FAIL'"), evaluatedWith: state)
        waitForExpectations(timeout: 20)
        print("RESULT one show: \(state.label)")
        XCTAssertEqual(state.label, "READY marked=1 kept=true undone= old=1,5 oldUndone=5")
    }

    /// Not for me: by type, with that type's categories; Already seen isn't in it.
    func testNotForMe() {
        let app = launch("lists-turned-down")
        XCTAssertTrue(app.staticTexts["Cats"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["The Mist"].exists, "Already seen isn't Not for me")
        shot(app, "turned-down-1")
        app.buttons["Category"].firstMatch.tap()
        sleep(1)
        XCTAssertFalse(app.buttons["Reality"].exists, "TV-only categories need the type")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)).tap()
        sleep(1)
        app.buttons["Type"].firstMatch.tap()
        sleep(1)
        shot(app, "turned-down-2-type")
        app.buttons["TV shows (2)"].firstMatch.tap()
        sleep(1)
        XCTAssertFalse(app.staticTexts["Cats"].exists)
        app.buttons["Category"].firstMatch.tap()
        sleep(1)
        XCTAssertTrue(app.buttons["Reality"].waitForExistence(timeout: 3))
        shot(app, "turned-down-3-category")
        app.buttons["Reality"].firstMatch.tap()
        sleep(1)
        XCTAssertTrue(app.staticTexts["The Bachelor"].exists)
        XCTAssertFalse(app.staticTexts["Riverdale"].exists)
    }

    func testAlreadySeenShows() {
        let app = launch("lists-shows")
        app.buttons["Lists"].firstMatch.tap()
        sleep(1)
        app.buttons["Already seen (1)"].firstMatch.tap()
        sleep(1)
        XCTAssertTrue(app.staticTexts["The Mist"].waitForExistence(timeout: 5))
        shot(app, "shows-already-seen")
    }

    /// For You's search on live AniList: the lists' rows, and a tap opens the details page.
    func testForYouSearch() {
        let app = launch("lists-search")
        let row = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Frieren'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 20))
        sleep(5)
        shot(app, "search-1")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Plan to watch' OR label BEGINSWITH 'Completed' OR label BEGINSWITH 'Remove from' OR label BEGINSWITH 'Watching'")).firstMatch.exists)
        row.tap()
        sleep(4)
        shot(app, "search-2-details")
        app.buttons["More like this"].firstMatch.tap()
        sleep(6)
        shot(app, "search-3-more-like-this")
    }

    /// A show's page: age and match bubbles on the cover and next to the score, never TV-14.
    func testServerItemPage() {
        let app = launch("lists-item")
        shot(app, "server-page")
        XCTAssertFalse(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'TV-14' OR label CONTAINS 'TV-MA' OR label CONTAINS 'PG-13'")).firstMatch.exists, "A raw age rating is shown")
        XCTAssertTrue(app.staticTexts["13+"].firstMatch.exists || app.staticTexts["17+"].firstMatch.exists)
    }

    func testCovers() {
        let app = launch("lists-covers")
        shot(app, "covers")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label MATCHES '[0-9]+%'")).firstMatch.exists, "No match on the covers")
    }

    func testMovieList() {
        let app = launch("lists-movies")
        shot(app, "movie-list")
        app.buttons["Filter"].firstMatch.tap()
        sleep(1)
        shot(app, "movie-list-genre")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)).tap()
        sleep(2)
        app.buttons["Sort"].firstMatch.tap()
        sleep(2)
        shot(app, "movie-list-sort")
    }

    func testLongTitleDetails() {
        let app = launch("lists-detail")
        app.buttons["Open details"].firstMatch.tap()
        sleep(4)
        shot(app, "detail-long-title")
        // The sheet must fit the screen: every text in it starts and ends inside the window.
        let window = app.windows.firstMatch.frame
        for view in app.textViews.allElementsBoundByIndex where view.exists {
            print("RESULT detail text \(view.frame) window \(window)")
            XCTAssertGreaterThanOrEqual(view.frame.minX, window.minX - 1, "Details sheet is wider than the screen")
            XCTAssertLessThanOrEqual(view.frame.maxX, window.maxX + 1, "Details sheet is wider than the screen")
        }
    }

    /// The plugin catalog offers Update only for a plugin with a newer version.
    func testPluginUpdates() {
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "plugins"
        app.launch()
        XCTAssertTrue(app.staticTexts["Sample B"].waitForExistence(timeout: 30))
        sleep(1)
        shot(app, "plugin-catalog-update")
        XCTAssertEqual(app.buttons.matching(identifier: "Update").count, 1)
        XCTAssertEqual(app.buttons.matching(identifier: "Install").count, 1)
        XCTAssertTrue(app.staticTexts["Installed"].exists)
        XCTAssertTrue(app.staticTexts["Latest 1.10.0.0 · you have 1.9.0.0"].exists)
    }

    /// The buttons of a pick card: one size, every text whole and on one line, on every iPhone and text size.
    private func checkPickButtons(_ mode: String, _ names: [String], textSize: String? = nil) {
        let app = launch(mode, textSize: textSize)
        let what = mode + (textSize == nil ? "" : "-large-text")
        app.swipeUp()   // small screens: the last row is further down
        sleep(1)
        shot(app, "pick-\(what)")
        let buttons = names.map { app.buttons[$0].firstMatch }
        for (n, b) in zip(names, buttons) { XCTAssertTrue(b.exists, "\(n) is there") }
        let frames = buttons.map(\.frame)
        print("RESULT pick buttons \(what) \(app.frame.width): \(zip(names, frames).map { "\($0) \($1.width.rounded())x\($1.height.rounded())" }.joined(separator: ", "))")
        for (n, f) in zip(names, frames) {
            XCTAssertEqual(f.height, frames[0].height, accuracy: 1, "\(n): one height")
            XCTAssertEqual(f.width, frames[0].width, accuracy: 1, "\(n): one width")
            XCTAssertGreaterThan(f.height, 40)
            XCTAssertLessThan(f.height, textSize == nil ? 56 : 70, "\(n): one line")
            XCTAssertGreaterThanOrEqual(f.minX, 0)
            XCTAssertLessThanOrEqual(f.maxX, app.frame.width)
        }
    }

    private let animeButtons = ["Plan to watch", "Details", "Not for me", "Watched", "More like this", "Another pick"]
    private let movieButtons = ["Add to My List", "Details", "Not for me", "Already seen", "More like this", "Another pick"]

    func testPickCard() { checkPickButtons("lists-pick", animeButtons) }
    func testPickCardMovies() {
        checkPickButtons("lists-pick-tmdb", movieButtons)
        // TMDB doesn't allow AI on its titles.
        XCTAssertFalse(XCUIApplication().staticTexts.matching(NSPredicate(format: "label CONTAINS 'Apple Intelligence'")).firstMatch.exists)
        XCTAssertFalse(XCUIApplication().buttons["Why would I like this?"].exists)
    }
    func testPickCardLargeText() { checkPickButtons("lists-pick", animeButtons, textSize: "UICTContentSizeCategoryXXXL") }
}
