import XCTest

/// Uses the app as a person would, on the simulator's drawn scene, and keeps pictures of every screen.
final class AppUITests: XCTestCase {
    private var app: XCUIApplication!
    override func setUp() { continueAfterFailure = true }

    private func start(_ extra: String...) { app = XCUIApplication(); app.launchArguments = ["-reset", "YES"] + extra; app.launch(); XCTAssertTrue(app.buttons["shutter"].waitForExistence(timeout: 20)) }
    private var finder: XCUIElement { app.descendants(matching: .any)["viewfinder"].firstMatch }
    private func shot(_ name: String) { let a = XCTAttachment(screenshot: app.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a) }
    private func tap(_ name: String, line: UInt = #line) { let b = app.buttons[name].firstMatch; XCTAssertTrue(b.waitForExistence(timeout: 5), "\(name) isn't there", line: line); b.tap() }
    /// The question about Photos comes from the system.
    private func allowPhotos() { let b = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"].firstMatch; if b.waitForExistence(timeout: 8) { b.tap() } }
    private func developed(line: UInt = #line) { XCTAssertTrue(app.descendants(matching: .any)["Developed photo"].waitForExistence(timeout: 60), "Never finished developing", line: line) }

    func test1Camera() throws {
        start(); sleep(2); shot("camera")
        // Everything a photo needs is on the screen, and big enough to touch.
        for b in ["Flash off", "Timer off", "Photos", "Settings", "Poses", "0.5 times zoom", "1 times zoom", "3 times zoom", "Front camera", "Last photo", "shutter"] { let e = app.buttons[b]; XCTAssertTrue(e.isHittable, b); XCTAssertGreaterThanOrEqual(min(e.frame.width, e.frame.height), 43.9, b) }
        try app.performAccessibilityAudit(for: [.hitRegion, .sufficientElementDescription, .trait])
        tap("0.5 times zoom"); sleep(2); shot("camera-0.5x"); tap("3 times zoom"); sleep(1); shot("camera-3x"); tap("Front camera"); sleep(1); shot("camera-front"); XCTAssertFalse(app.buttons["Flash off"].exists); tap("1 times zoom")
        finder.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.5)).tap(); shot("focus")
        app.sliders["Exposure"].adjust(toNormalizedSliderPosition: 0.75); let back = app.buttons["Set Exposure back to 0 EV"]; XCTAssertNotEqual(app.sliders["Exposure"].value as? String, "0 EV"); sleep(1); shot("brighter"); back.tap(); sleep(1); shot("back-to-0"); XCTAssertEqual(app.sliders["Exposure"].value as? String, "0 EV")
        tap("Timer off"); tap("Timer 3 s"); XCTAssertTrue(app.buttons["Timer 10 s"].exists); app.buttons["shutter"].tap(); XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label ENDSWITH ' seconds'")).firstMatch.waitForExistence(timeout: 4)); shot("timer"); app.buttons["Stop the timer"].firstMatch.tap(); sleep(3); XCTAssertNotEqual(app.buttons["Last photo"].value as? String, "Developing")
        for next in ["Flash auto", "Flash on", "Flash off"] { app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Flash'")).firstMatch.tap(); XCTAssertTrue(app.buttons[next].waitForExistence(timeout: 2), next) }
    }

    func test2PhotoFromShutterToPhotos() {
        start("-raw", "YES"); app.buttons["shutter"].tap(); allowPhotos(); sleep(1); tap("Last photo"); developed(); shot("review")
        XCTAssertFalse(app.buttons["Save copy"].isEnabled, "A new photo is saved by itself")
        tap("Compare"); sleep(4); shot("compare"); app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Photo as'")).element(boundBy: 3).tap(); developed(); shot("another-film"); XCTAssertTrue(app.buttons["Save copy"].isEnabled)
        tap("Auto edit"); developed(); sleep(1); shot("auto-edit"); tap("Compare"); sleep(4); shot("compare-edits"); tap("Close"); tap("Close")
        let ask = app.alerts["Save a copy?"]; XCTAssertTrue(ask.waitForExistence(timeout: 5)); shot("unsaved"); ask.buttons["Save copy"].tap()
        XCTAssertTrue(app.buttons["shutter"].waitForExistence(timeout: 20)); shot("saved")
        // A photo Silverlab made opens as it is, without a second film. The RAW file next to it takes any film.
        for (name, original) in [("Night 800T", true), (":", false)] {         // the RAW has no name, only a time
            tap("Photos"); tap("Choose from Photos"); let made = app.images.matching(NSPredicate(format: "label CONTAINS %@", name)).firstMatch
            XCTAssertTrue(made.waitForExistence(timeout: 30), name); made.tap(); developed(); shot(original ? "opened" : "opened-raw"); XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Original'")).firstMatch.exists, original); tap("Close")
        }
    }

    func test3NightAndRawFile() {
        start("-light", "3", "-raw", "YES"); app.buttons["shutter"].tap(); shot("hold-still"); allowPhotos()
        sleep(2); tap("Last photo"); developed(); shot("night")
    }

    func test4Pages() throws {
        start(); tap("Settings"); sleep(1); shot("settings"); try app.performAccessibilityAudit(for: [.hitRegion, .sufficientElementDescription, .trait]); tap("Grid lines, On"); app.swipeUp(); shot("settings-2")
        for (name, start) in [("Privacy", "Silverlab privacy policy"), ("Licences", "Silverlab's Cinema")] {
            tap(name); XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", start)).firstMatch.waitForExistence(timeout: 5), "\(name) is empty"); shot(name); tap("Close")
        }
        tap("Close"); sleep(1); shot("grid")
        tap("All looks"); sleep(1); shot("guide"); app.swipeUp(velocity: .fast); shot("guide-2"); tap("Close")
        tap("Poses"); sleep(1); shot("poses"); app.scrollViews.element(boundBy: 1).buttons.element(boundBy: 1).tap(); sleep(1); shot("pose"); finder.swipeLeft(); sleep(1); shot("next-pose"); tap("Flip"); tap("Hide"); XCTAssertTrue(app.buttons["Poses"].waitForExistence(timeout: 2))
    }

    func test5WithoutTheCamera() { start("-refuse", "YES"); XCTAssertTrue(app.buttons["Allow camera"].waitForExistence(timeout: 5)); XCTAssertFalse(app.buttons["shutter"].isEnabled); shot("no-camera") }
    func test6LargeText() { start("-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"); sleep(1); XCTAssertTrue(app.buttons["shutter"].isHittable); shot("large-text"); tap("Settings"); sleep(1); shot("large-settings") }
}
