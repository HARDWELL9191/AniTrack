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
}
