package com.opdcode.licenses

/** The families of components the iPhone app ships, in the order the screen shows them. */
enum class LicenseGroup(val title: String) {
    KOTLIN("Kotlin"),
    COMPOSE("Compose"),
    NETWORKING("Networking"),
    OTHER("Fonts and other"),
    CONTENT("Design content"),
}

/**
 * One shipped component. [artifacts] are the published `group:name` modules this row covers;
 * [shipsIn] names the place in the app of a component that is not code; [note] is a caveat.
 */
data class LicenseEntry(
    val group: LicenseGroup,
    val name: String,
    val version: String,
    val license: String,
    val url: String,
    val artifacts: List<String> = emptyList(),
    val shipsIn: String? = null,
    val note: String? = null,
)

/** A licence text the app carries under `assets/`. */
data class LicenseText(val title: String, val assetPath: String)

/** What the framework is linked from; `./gradlew :code:dependencies` in `ios/` lists it. */
object Licenses {
    val entries: List<LicenseEntry> = listOf(
        LicenseEntry(
            LicenseGroup.KOTLIN, "Kotlin standard library and runtime", "2.4.21", "Apache-2.0", "https://kotlinlang.org",
        ),
        LicenseEntry(
            LicenseGroup.KOTLIN, "kotlinx.coroutines", "1.11.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines",
        ),
        LicenseEntry(
            LicenseGroup.KOTLIN, "kotlinx.serialization", "1.13.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization",
        ),
        LicenseEntry(
            LicenseGroup.KOTLIN, "kotlinx-datetime", "0.7.1", "Apache-2.0", "https://github.com/Kotlin/kotlinx-datetime",
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Compose Multiplatform", "1.13.0", "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform",
            note = "runtime, foundation, Material 3 and the AndroidX libraries under them",
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Material icons", "1.7.3", "Apache-2.0", "https://github.com/google/material-design-icons",
        ),
        LicenseEntry(
            LicenseGroup.NETWORKING, "Okio", "3.17.0", "Apache-2.0", "https://github.com/square/okio",
        ),
        LicenseEntry(LicenseGroup.OTHER, "Skia and Skiko", "with Compose 1.13.0", "BSD-3-Clause", "https://skia.org", note = "Skiko itself is Apache-2.0"),
        LicenseEntry(
            LicenseGroup.OTHER, "JetBrains Mono Nerd Font Mono NL", "3.5.1", "OFL-1.1", "https://github.com/ryanoasis/nerd-fonts",
            shipsIn = "font/jetbrains_mono_nl_*.ttf",
            note = "eight weights",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Bricolage Grotesque", "1.001", "OFL-1.1", "https://github.com/ateliertriay/bricolage",
            shipsIn = "font/bricolage_grotesque.ttf",
            note = "one variable file",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Instrument Sans", "1.000", "OFL-1.1", "https://github.com/Instrument/instrument-sans",
            shipsIn = "font/instrument_sans*.ttf",
            note = "two variable files",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "Open Design", "cf58d3857424", "Apache-2.0", "https://github.com/nexu-io/open-design",
            shipsIn = "assets/od",
            note = "design systems, templates and craft guides; some files are shortened, none is official or affiliated",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "awesome-design-md", "via Open Design", "MIT", "https://github.com/VoltAgent/awesome-design-md",
            shipsIn = "assets/od",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "awesome-design-skills", "via Open Design", "MIT", "https://github.com/bergside/awesome-design-skills",
            shipsIn = "assets/od",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "taste-skill", "via Open Design", "MIT", "https://github.com/Leonxlnx/taste-skill",
            shipsIn = "assets/od",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "kami", "via Open Design", "MIT", "https://github.com/tw93/kami",
            shipsIn = "assets/od",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "tom-modern-html-style-rule", "via Open Design", "MIT", "https://github.com/Tom-Opencart/tom-modern-html-style-rule",
            shipsIn = "assets/od",
        ),
        LicenseEntry(
            LicenseGroup.CONTENT, "refero_skill", "via Open Design", "MIT", "https://github.com/referodesign/refero_skill",
            shipsIn = "assets/od",
        ),
    )

    val licenceTexts: List<LicenseText> = listOf(
        LicenseText("Apache License 2.0", "licenses/apache-2.0.txt"),
        LicenseText("MIT License: design content", "licenses/design-content-mit.txt"),
        LicenseText("BSD 3-Clause License: Skia", "../skia-bsd.txt"),
        LicenseText("SIL Open Font License 1.1: bundled fonts", "licenses/ofl-1.1.txt"),
    )
}
