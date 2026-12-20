import XCTest

/// Diagnosis: does typed text reach the TMDB key field? Logs the keyboard, focus and the field's
/// contents step by step, so a test-environment problem and a real app problem look different.
final class KeyEntryDiagUITests: XCTestCase {
    override func setUp() { continueAfterFailure = true }

    private func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func report(_ app: XCUIApplication, _ field: XCUIElement, _ step: String) {
        let focus = (field.value(forKey: "hasKeyboardFocus") as? Bool).map { $0 ? "yes" : "no" } ?? "?"
        let value = (field.value as? String) ?? "nil"
        let save = app.buttons["Save and find picks"]
        print("DIAG \(step): keyboards=\(app.keyboards.count) keys=\(app.keyboards.keys.count) focus=\(focus) value=\"\(value)\" (\(value.count) chars) saveEnabled=\(save.exists ? String(save.isEnabled) : "missing") doneButtons=\(app.buttons.matching(identifier: "Done").count)")
    }

    func testKeyEntry() {
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "foryou"
        app.launch()
        let field = app.secureTextFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30), "key field")
        report(app, field, "1 before tap")
        field.tap()
        _ = app.keyboards.firstMatch.waitForExistence(timeout: 5)
        report(app, field, "2 after tap (waited up to 5 s for a keyboard)")
        shot(app, "diag-after-tap")
        field.typeText("abcdef")
        report(app, field, "3 after typeText(abcdef)")
        shot(app, "diag-after-typeText")
        // The on-screen keyboard's own keys, like a finger, when there is one.
        if app.keyboards.firstMatch.exists {
            for k in ["g", "h", "i"] {
                let key = app.keyboards.keys[k]
                if key.exists { key.tap() } else { print("DIAG key \(k) not on the keyboard") }
            }
            report(app, field, "4 after tapping keys g h i")
        } else {
            print("DIAG 4 skipped: no on-screen keyboard")
        }
        // Pasting, the way most people enter a TMDB key.
        UIPasteboard.general.string = "PASTED123"
        field.press(forDuration: 1.2)
        let paste = app.menuItems["Paste"].exists ? app.menuItems["Paste"] : app.buttons["Paste"]
        if paste.waitForExistence(timeout: 3) {
            paste.tap()
            sleep(1)
            if app.alerts.count > 0 || app.buttons["Allow Paste"].exists { app.buttons["Allow Paste"].tap(); sleep(1) }
            report(app, field, "5 after paste")
        } else {
            print("DIAG 5 no Paste menu after a long press")
        }
        shot(app, "diag-end")
    }

    private func saveReport(_ app: XCUIApplication, _ step: String) {
        let save = app.buttons["Save and find picks"]
        let dones = app.buttons.matching(identifier: "Done").allElementsBoundByIndex.map { "\($0.frame) hittable=\($0.isHittable)" }
        print("DIAG \(step): keyboard=\(app.keyboards.count) spinner=\(app.activityIndicators["tmdb-checking"].exists) error=\(app.staticTexts["tmdb-error"].exists ? app.staticTexts["tmdb-error"].label : "none") field=\(app.secureTextFields.firstMatch.exists) save=\(save.exists ? "\(save.frame) enabled=\(save.isEnabled) hittable=\(save.isHittable)" : "gone") dones=\(dones)")
    }

    /// Type a fake key, tap Save once and twice: does the first tap do anything?
    func testSaveTap() {
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "foryou"
        app.launch()
        let field = app.secureTextFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap(); field.typeText("0123456789abcdef0123456789abcdef")
        saveReport(app, "S1 typed, before Save")
        shot(app, "save-1-before")
        app.buttons["Save and find picks"].tap()
        usleep(300_000); saveReport(app, "S2 0.3 s after first Save tap")
        sleep(3); saveReport(app, "S3 3 s after first Save tap")
        shot(app, "save-2-after-first")
        if !app.staticTexts["tmdb-error"].waitForExistence(timeout: 15) {
            saveReport(app, "S4 15 s later, still nothing: second Save tap")
            app.buttons["Save and find picks"].tap()
            sleep(3); saveReport(app, "S5 3 s after second Save tap")
            _ = app.staticTexts["tmdb-error"].waitForExistence(timeout: 15)
            saveReport(app, "S6 end")
        } else {
            saveReport(app, "S4 error shown after the first tap")
        }
        shot(app, "save-3-end")
    }

    /// Close the keyboard with Done first, then Save.
    func testSaveAfterDone() {
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "foryou"
        app.launch()
        let field = app.secureTextFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap(); field.typeText("0123456789abcdef0123456789abcdef")
        let done = app.buttons.matching(identifier: "Done").firstMatch
        if done.exists { done.tap() }
        sleep(1); saveReport(app, "D1 after Done")
        app.buttons["Save and find picks"].tap()
        sleep(3); saveReport(app, "D2 3 s after Save")
        _ = app.staticTexts["tmdb-error"].waitForExistence(timeout: 15)
        saveReport(app, "D3 end")
        shot(app, "done-then-save-end")
    }

    /// With the keyboard up: tap Save at its left end, centre and lower edge; once with the app's
    /// keyboard Done bar and once without it.
    private func spots(noDoneBar: Bool) {
        let tag = noDoneBar ? "no-donebar" : "with-donebar"
        for (name, dx, dy) in [("left", 0.08, 0.5), ("centre", 0.5, 0.5), ("lower", 0.5, 0.9)] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "foryou"
            if noDoneBar { app.launchEnvironment["JELLYRECO_DIAG_NO_DONEBAR"] = "1" }
            app.launch()
            let field = app.secureTextFields.firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 30))
            field.tap(); field.typeText("uitestvalidkey0000000000000000000")
            let save = app.buttons["Save and find picks"]
            save.coordinate(withNormalizedOffset: CGVector(dx: dx, dy: dy)).tap()
            let worked = field.waitForNonExistence(timeout: 8)
            print("DIAG SPOT \(tag) \(name): \(worked ? "SAVE WORKED (card replaced)" : "nothing happened") keyboard=\(app.keyboards.count)")
            if !worked { shot(app, "spot-\(tag)-\(name)") }
            app.terminate()
        }
    }
    func testSpotsWithDoneBar() { spots(noDoneBar: false) }
    func testSpotsWithoutDoneBar() { spots(noDoneBar: true) }

    /// With the keyboard up, is only Save dead, or every tap in the app? The "All" filter at the top.
    func testOtherTapWhileTyping() {
        let app = XCUIApplication()
        app.launchEnvironment["JELLYRECO_UITEST"] = "foryou"
        app.launch()
        let field = app.secureTextFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        let all = app.buttons.matching(NSPredicate(format: "label CONTAINS 'All'")).firstMatch
        print("DIAG O0 filter button: exists=\(all.exists) frame=\(all.frame)")
        // Baseline: the filter opens with no keyboard.
        all.tap(); sleep(1)
        let menuNoKb = app.buttons.count
        print("DIAG O1 no keyboard: menus=\(app.collectionViews.count) buttons=\(menuNoKb) shows-menu=\(app.otherElements["Popover"].exists || app.collectionViews.count > 0)")
        shot(app, "other-1-no-keyboard")
        XCUIApplication().coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)).tap(); sleep(1)
        app.terminate(); app.launch()
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap(); field.typeText("abc")
        print("DIAG O2 typing: keyboard=\(app.keyboards.count)")
        all.tap(); sleep(1)
        print("DIAG O3 tapped filter while typing: keyboard=\(app.keyboards.count) menus=\(app.collectionViews.count) buttons=\(app.buttons.count) (no keyboard baseline buttons=\(menuNoKb))")
        shot(app, "other-2-while-typing")
        // And a plain tap on the card's text (should close the keyboard: tap outside a field).
        app.staticTexts["Connect TMDB"].tap(); sleep(1)
        print("DIAG O4 tapped card title while typing: keyboard=\(app.keyboards.count)")
    }

    /// Which part of the keyboard Done bar makes Save dead while typing.
    func testVariants() {
        for round in 1...3 { for style in ["element", "coordinate"] {
        for (tag, env) in [("as-is", [String]()), ("no-donebar", ["JELLYRECO_DIAG_NO_DONEBAR"]),
                           ("no-scrolldismiss", ["JELLYRECO_DIAG_NO_SCROLLDISMISS"]),
                           ("neither", ["JELLYRECO_DIAG_NO_DONEBAR", "JELLYRECO_DIAG_NO_SCROLLDISMISS"])] {
            let app = XCUIApplication()
            app.launchEnvironment["JELLYRECO_UITEST"] = "foryou"
            for e in env { app.launchEnvironment[e] = "1" }
            app.launch()
            let field = app.secureTextFields.firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 30))
            field.tap(); field.typeText("uitestvalidkey0000000000000000000")
            let dones = app.buttons.matching(identifier: "Done").allElementsBoundByIndex.map { "\($0.frame)" }
            if style == "coordinate" {
                app.buttons["Save and find picks"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            } else {
                app.buttons["Save and find picks"].tap()
            }
            let worked = field.waitForNonExistence(timeout: 8)
            print("DIAG VARIANT \(tag) \(style) round \(round): \(worked ? "SAVE WORKED" : "nothing happened") keyboard=\(app.keyboards.count) dones=\(dones.count)")
            if round == 1 { shot(app, "variant-\(tag)-\(style)") }
            app.terminate()
        }
        } }
    }
}
