import XCTest

/// Uses the app the way a person does, against tools/fixture.py, a model server with prepared answers.
/// Screenshots go to SHOTS_DIR.
final class OpdCodeUITests: XCTestCase {
    private let app = XCUIApplication()
    private let server = "http://127.0.0.1:8791/v1"

    override func setUp() { continueAfterFailure = false }

    override func tearDown() {
        if (testRun?.failureCount ?? 0) > 0 {
            shot("FAIL-" + name.filter(\.isLetter))
            if let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] {
                try? app.debugDescription.write(toFile: dir + "/FAIL-" + name.filter(\.isLetter) + ".txt", atomically: true, encoding: .utf8)
            }
        }
    }

    private func shot(_ name: String) {
        pause(1)
        guard let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] else { return }
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent(name + ".png"))
    }

    private func pause(_ seconds: TimeInterval) { RunLoop.current.run(until: Date().addingTimeInterval(seconds)) }

    /// Anything that says `part`: as its label, what is typed in it, or what stands there until then.
    private func find(_ part: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@ OR placeholderValue CONTAINS %@", part, part, part)).firstMatch
    }

    private func see(_ part: String, _ wait: TimeInterval = 30, line: UInt = #line) {
        XCTAssertTrue(find(part).waitForExistence(timeout: wait), "no “\(part)” on screen", line: line)
    }

    /// Scrolls until it can be touched, and touches it. A row and its text are two elements of the same name; either will do.
    private func tap(_ part: String, _ wait: TimeInterval = 20, line: UInt = #line) {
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

    private func type(_ text: String, into part: String, line: UInt = #line) {
        tap(part, line: line)
        let lesson = app.buttons["Continue"]
        if app.keyboards.firstMatch.waitForExistence(timeout: 6), lesson.exists { lesson.tap() }
        app.typeText(text)
        pause(0.5)
    }

    private func launch(reset: Bool = true) {
        app.launchArguments = reset ? ["-reset"] : []
        app.launch()
    }

    /// From a fresh install to the home screen with a key for the fixture.
    private func connect() {
        launch()
        see("Watch it get built", 60)
        tap("18 more")
        tap("Other (OpenAI-compatible)")
        type("127.0.0.1:8791", into: "Server address")
        type("sk-0123456789abWXYZ", into: "Other (OpenAI-compatible) key")
        tap("Check key and start")
        see("What should we make?", 40)
    }

    private func build(_ request: String, kind: String? = nil) {
        if let kind { tap(kind) }
        type(request, into: kind == nil ? "Describe a page" : "Describe a script")
        tap("Build it")
        see("Pick a model", 10)
        tap("maker-1")
    }

    private func answerNotices() {
        let system = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = system.buttons["Allow"]
        if allow.waitForExistence(timeout: 8) { allow.tap() }
    }

    func test1BuildAPage() {
        launch()
        see("Watch it get built", 60)
        shot("01-first")
        tap("18 more")
        tap("Other (OpenAI-compatible)")
        type("127.0.0.1:8791", into: "Server address")
        type("wrong-0123456789", into: "Other (OpenAI-compatible) key")
        tap("Check key and start")
        see("Key rejected", 40)
        shot("02-key-rejected")
        connect()
        shot("03-home")
        build("A bakery page")
        answerNotices()
        // The hidden page has been loaded, measured and listened to.
        see("Bread every morning", 1, soft: true)
        see("The last step said", 120)
        see("Harbour Bakery")
        see("The oven is cold")
        see("was blocked by the preview")
        shot("04-chat")
        tap("See the page")
        let page = app.webViews.firstMatch
        XCTAssertTrue(page.staticTexts["Bread every morning"].waitForExistence(timeout: 60), "the page is not shown")
        XCTAssertTrue(page.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Script ran, fetched'")).firstMatch.waitForExistence(timeout: 20), "the page's script did not run or could not fetch")
        shot("05-page")
        page.links["About the bakery"].tap()
        XCTAssertTrue(page.staticTexts["Since 1921"].waitForExistence(timeout: 20), "the link went nowhere")
        tap("Load the page again")
        tap("about.html")
        tap("index.html")
        XCTAssertTrue(page.links["Leave the page"].waitForExistence(timeout: 20))
        page.links["Leave the page"].tap()
        see("Open this in your browser?")
        tap("Cancel")
        tap("Messages from the page")
        see("The oven is cold")
        shot("06-messages")
        tap("Messages from the page")
        tap("Shown at phone width")
        tap("Desktop")
        pause(2)
        shot("07-desktop")
        tap("Full screen")
        pause(1)
        shot("08-full")
        tap("Leave full screen")
        tap("Code")
        tap("index.html")
        see("Harbour Bakery")
        shot("09-code")
    }

    func test2RunPrograms() {
        connect()
        build("Something that adds up", kind: "Any code")
        answerNotices()
        see("The last step said", 150)
        see("total 42")
        shot("20-ran")
        tap("Open it")
        XCTAssertTrue(app.webViews.firstMatch.buttons.firstMatch.waitForExistence(timeout: 30))
        app.webViews.firstMatch.buttons.firstMatch.tap()
        XCTAssertTrue(app.webViews.firstMatch.staticTexts.matching(NSPredicate(format: "label CONTAINS 'total 42'")).firstMatch.waitForExistence(timeout: 60), "the program printed nothing")
        shot("21-output")
    }

    /// Python is a download of the first run, so this needs the internet.
    func test3Python() {
        connect()
        build("Some python", kind: "Any code")
        answerNotices()
        see("The last step said", 240)
        see("sum 45 3")
        shot("30-python")
    }

    func test4QuestionsRelaunchAndSettings() {
        connect()
        build("Please ask me something")
        answerNotices()
        see("Which colour?", 60)
        shot("40-question")
        tap("Green")
        see("The last step said", 60)
        app.terminate()
        launch(reset: false)
        see("What should we make?", 60)
        // The key is read back from the Keychain's seal, and the project from its folder.
        see("Your projects")
        tap("Settings and keys")
        shot("41-settings")
        tap("Light")
        pause(1)
        shot("42-light")
        tap("Open-source licences")
        see("Compose Multiplatform")
        shot("43-licences")
        tap("BSD 3-Clause License: Skia")
        see("Google Inc")
        tap("Back")
        tap("Keys and usage")
        see("127.0.0.1")
        shot("44-keys")
    }

    func test5TemplatesAndFiles() {
        launch()
        tap("Look around first", 60)
        see("What should we make?")
        pause(2)
        shot("50-shelf")
        tap("See all")
        shot("51-templates")
        tap("See an example")
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 30))
        pause(4)
        shot("52-example")
        tap("Use this template")
        see("What should we make?")
        tap("Design system")
        pause(2)
        shot("53-systems")
        tap("Neutral Modern")
        tap("More ways to start")
        tap("Import a project from a zip file")
        pause(4)
        shot("54-files")
    }

    /// Only looks; what it looks for may be gone again.
    private func see(_ part: String, _ wait: TimeInterval, soft _: Bool) { _ = find(part).waitForExistence(timeout: wait) }
}
