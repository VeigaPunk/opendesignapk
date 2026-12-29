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

    func see(_ part: String, _ wait: TimeInterval = 30, line: UInt = #line) {
        XCTAssertTrue(find(part).waitForExistence(timeout: wait), "no “\(part)” on screen", line: line)
    }

    /// Scrolls until it can be touched, and touches it. A row and its text are two elements of the same name; either will do.
    func tap(_ part: String, _ wait: TimeInterval = 20, line: UInt = #line) {
        see(part, wait, line: line)
        let named = NSPredicate(format: "label == %@", part)
        let screen = app.windows.firstMatch.frame
        for turn in 0 ..< 14 {
            let exact = app.descendants(matching: .any).matching(named)
            let found = exact.firstMatch.exists ? exact.firstMatch : find(part)
            let frame = found.frame
            if frame.height > 0, frame.midY > 100, frame.midY < screen.height - 70 {
                // The middle of the element: Compose draws the whole screen itself, and what lies on top of what is not known to XCTest.
                app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: min(max(frame.midX, 8), screen.width - 8), dy: frame.midY)).tap()
                return
            }
            let up = frame.midY >= screen.height - 70 || (frame.height == 0 && turn < 8)
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: up ? 0.7 : 0.35))
            from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: up ? 0.35 : 0.7)))
            pause(0.6)
        }
        XCTFail("“\(part)” cannot be reached", line: line)
    }

    func type(_ text: String, into part: String, line: UInt = #line) {
        tap(part, line: line)
        let lesson = app.buttons["Continue"]
        if app.keyboards.firstMatch.waitForExistence(timeout: 6), lesson.exists { lesson.tap() }
        app.typeText(text)
        pause(0.5)
    }

    func launch(reset: Bool = true) {
        app.launchArguments = reset ? ["-reset"] : []
        app.launch()
    }
}
