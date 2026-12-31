import XCTest

/// What the tests of both apps use to work with a screen that Compose draws.
/// Screenshots go to SHOTS_DIR.
class ScreenTests: XCTestCase {
    let app = XCUIApplication()

    override func setUp() { continueAfterFailure = false }

    override func tearDown() {
        if (testRun?.failureCount ?? 0) > 0 {
            shot("FAIL-" + name.filter(\.isLetter))
            if let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] {
                try? app.debugDescription.write(toFile: dir + "/FAIL-" + name.filter(\.isLetter) + ".txt", atomically: true, encoding: .utf8)
            }
        }
    }

    func shot(_ name: String) {
        pause(1)
        guard let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] else { return }
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent(name + ".png"))
    }

    func pause(_ seconds: TimeInterval) { RunLoop.current.run(until: Date().addingTimeInterval(seconds)) }

    /// Anything that says `part`: as its label, what is typed in it, or what stands there until then.
    func find(_ part: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@ OR placeholderValue CONTAINS %@", part, part, part)).firstMatch
    }

    /// Compose names only what is in view, so what does not come by itself is looked for further down the page, then further up.
    func see(_ part: String, _ wait: TimeInterval = 30, line: UInt = #line) {
        let end = Date().addingTimeInterval(wait)
        if find(part).waitForExistence(timeout: min(wait, 5)) { return }
        repeat {
            if looked(for: part) { return }
        } while find(part).waitForExistence(timeout: max(1, min(10, end.timeIntervalSinceNow))) == false && Date() < end
        XCTAssertTrue(find(part).exists, "no “\(part)” on screen", line: line)
    }

    private func looked(for part: String) -> Bool {
        for turn in 0 ..< 15 {
            scroll(down: turn < 6)
            if find(part).exists { return true }
        }
        return false
    }

    /// Where it is once it has stopped moving.
    private func stillFrame(of element: XCUIElement) -> CGRect {
        var last = CGRect.zero
        for _ in 0 ..< 10 {
            guard element.exists else { return .zero }
            let now = element.frame
            if now == last { return now }
            last = now
            pause(0.2)
        }
        return last
    }

    /// Moves the page by about a third of the screen, above the keyboard if there is one.
    func scroll(down: Bool) {
        let screen = app.windows.firstMatch.frame, keyboard = app.keyboards.firstMatch
        let bottom = (keyboard.exists ? min(keyboard.frame.minY, screen.height) : screen.height) - 90, top = max(130, bottom - 300)
        func at(_ y: CGFloat) -> XCUICoordinate { app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 16, dy: y)) }
        // Held at the end, so that the page stands still there and does not run on past what is looked for.
        at(down ? bottom : top).press(forDuration: 0.05, thenDragTo: at(down ? top : bottom), withVelocity: .default, thenHoldForDuration: 0.2)
        pause(0.4)
    }

    /// Scrolls until it can be touched, and touches it. A row and its text are two elements of the same name; either will do.
    func tap(_ part: String, _ wait: TimeInterval = 20, line: UInt = #line) {
        see(part, wait, line: line)
        let named = NSPredicate(format: "label == %@", part)
        let screen = app.windows.firstMatch.frame
        for turn in 0 ..< 14 {
            let exact = app.descendants(matching: .any).matching(named)
            let found = exact.firstMatch.exists ? exact.firstMatch : find(part)
            let frame = stillFrame(of: found)
            let keyboard = app.keyboards.firstMatch
            let bottom = (keyboard.exists ? min(keyboard.frame.minY, screen.height) : screen.height) - (turn > 1 ? 40 : 70)
            // What stays right under the clock is in the bar at the top; anything else there can be scrolled away from under it.
            if frame.height > 0, frame.midY > (turn > 1 ? 60 : 110), frame.midY < bottom {
                // The middle of the element: Compose draws the whole screen itself, and what lies on top of what is not known to XCTest.
                app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: min(max(frame.midX, 8), screen.width - 8), dy: frame.midY)).tap()
                return
            }
            scroll(down: frame.midY >= bottom || (frame.height == 0 && turn < 8))
        }
        XCTFail("“\(part)” cannot be reached", line: line)
    }

    /// Touches the first thing named `part` under the one that says `title`, where every card has a button of the same name.
    func tap(_ part: String, under title: String, line: UInt = #line) {
        see(title, line: line)
        for _ in 0 ..< 8 {
            let above = stillFrame(of: find(title))
            if above.height > 0 {
                let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", part)).allElementsBoundByIndex
                let frame = all.map(\.frame).filter { $0.height > 0 && $0.midY > above.maxY }.min { $0.midY < $1.midY }
                if let frame, frame.midY < app.windows.firstMatch.frame.height - 70 {
                    app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: frame.midX, dy: frame.midY)).tap()
                    return
                }
            }
            scroll(down: above.height > 0)
        }
        XCTFail("no “\(part)” under “\(title)”", line: line)
    }

    func type(_ text: String, into part: String, line: UInt = #line) {
        let ready = app.descendants(matching: .any).matching(NSPredicate(format: "hasKeyboardFocus == true")).firstMatch
        // A busy Mac loses a touch now and then: the field is then touched again, as a person would.
        for _ in 0 ..< 3 {
            tap(part, line: line)
            if ready.waitForExistence(timeout: 6) { break }
        }
        let lesson = app.buttons["Continue"]
        if app.keyboards.firstMatch.waitForExistence(timeout: 6), lesson.waitForExistence(timeout: 1) { lesson.tap() }
        app.typeText(text)
        pause(0.5)
    }

    func launch(reset: Bool = true) {
        app.launchArguments = reset ? ["-reset"] : []
        app.launch()
    }
}
