import XCTest

/// Uses the app the way a person does, against tools/mock-cloud.py, a pretend Open Design Cloud, and tools/gateway.py,
/// a pretend gateway whose certificate nobody but its pairing link vouches for.
final class OpdStudioUITests: ScreenTests {
    private func open(reset: Bool = true) {
        app.launchArguments = (reset ? ["-reset"] : []) + ["-cloud", "http://127.0.0.1:8899"]
        app.launch()
    }

    private func notNow() {
        for place in [app, XCUIApplication(bundleIdentifier: "com.apple.springboard")] {
            let button = place.buttons["Not Now"]
            if button.waitForExistence(timeout: 3) { button.tap() }
        }
    }

    private func connect(key: String = "pretend-key-1234") {
        open()
        see("Use an Open Design key", 60)
        tap("Use an Open Design key")
        type(key, into: "API key")
        tap("Connect")
        notNow()
    }

    private func pair(_ file: String = "pair-link") throws {
        open()
        see("Scan the pairing code", 60)
        let folder = try XCTUnwrap(ProcessInfo.processInfo.environment["SHOTS_DIR"])
        app.open(try XCTUnwrap(URL(string: String(contentsOfFile: folder + "/\(file).txt", encoding: .utf8))))
        see("The certificate from the QR is pinned to this gateway.")
    }

    func test1MakeAPicture() {
        open()
        see("Use an Open Design key", 60)
        shot("01-first")
        connect(key: "wrong-key-9999")
        see("That key was not accepted", 60)
        shot("02-refused")
        connect()
        see("Generate image", 60)
        shot("03-studio")
        if find("None chosen").exists {
            tap("Choose a model")
            tap("GPT Image 2.0")
        }
        type("A harbour in the morning", into: "Describe the picture")
        tap("Generate image")
        see("Confirm generation")
        shot("04-price")
        tap("Confirm")
        pause(12)
        shot("05-made")
        tap("Library")
        pause(3)
        shot("06-library")
        // It is still there, and so is the key, after the app was closed for good.
        app.terminate()
        open(reset: false)
        see("Library", 60)
        tap("Library")
        see("AI generated", 30)
        tap("AI generated")
        pause(3)
        shot("07-picture")
        see("A harbour in the morning")
    }

    func test2MakeAFilm() {
        connect()
        see("Generate image", 60)
        tap("Video")
        if find("None chosen").exists {
            tap("Choose a model")
            tap("Seedance 2.5")
        }
        type("Waves", into: "Describe the clip")
        tap("Generate video")
        see("Confirm generation")
        tap("Confirm")
        pause(14)
        tap("Library")
        see("AI generated", 40)
        pause(2)
        shot("10-film-in-library")
        tap("AI generated")
        pause(4)
        shot("11-film")
    }

    func test3PairWithAGateway() throws {
        // A gateway that shows another certificate gets nothing.
        try pair("bad-link")
        tap("Pair")
        pause(4)
        shot("20-wrong-certificate")
        XCTAssertEqual(app.state, .runningForeground, "a wrong certificate ends the app")
        see("Pair a gateway", 10)
        XCTAssertFalse(find("Design").exists && !find("Pair a gateway").exists, "paired with the wrong certificate")
        try pair()
        shot("21-pairing")
        tap("Pair")
        XCTAssertTrue(find("Library").waitForExistence(timeout: 60), "not paired")
        tap("Library")
        see("harbour.png")
        see("waves.mp4")
        pause(3)
        shot("22-library")
        tap("waves.mp4")
        pause(5)
        shot("23-film")
    }

    func test4LookAtADesign() throws {
        try pair()
        tap("Pair")
        see("Library", 60)
        tap("Design")
        see("Harbour Bakery")
        shot("30-projects")
        tap("Harbour Bakery")
        tap("Preview")
        let page = app.webViews.firstMatch
        XCTAssertTrue(page.staticTexts["Bread every morning"].waitForExistence(timeout: 40), "the page is not shown")
        XCTAssertTrue(page.staticTexts["Script ran on rgb(255, 244, 226)"].waitForExistence(timeout: 20), "its script or its style did not run")
        shot("31-preview")
        page.links["About the bakery"].tap()
        XCTAssertTrue(page.staticTexts["Since 1921"].waitForExistence(timeout: 20), "the link went nowhere")
    }

    func test5SettingsAndScanner() {
        open()
        see("Scan the pairing code", 60)
        tap("Scan the pairing code")
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if allow.waitForExistence(timeout: 8) { allow.tap() }
        pause(2)
        shot("40-scanner")
        connect()
        see("Generate image", 60)
        tap("Settings")
        see("Ask before paid calls")
        shot("41-settings")
        tap("Light")
        pause(1)
        shot("42-light")
        tap("Open-source licences")
        see("Skia and Skiko", 1)
        shot("43-licences")
        tap("Back")
        tap("Connections")
        see("YouTube")
        shot("44-connections")
        tap("YouTube")
        shot("45-youtube")
    }
}
