package com.opdcode.licenses

/** The families of components the APK ships, in the order the screen shows them. */
enum class LicenseGroup(val title: String) {
    KOTLIN("Kotlin"),
    COMPOSE("Compose"),
    ANDROIDX("AndroidX"),
    NETWORKING("Networking"),
    OTHER("Fonts and other"),
    CONTENT("Design content"),
}

/**
 * One shipped component. [artifacts] are the published `group:name` modules this row covers;
 * [shipsIn] names the place in the APK of a component that is not code; [note] is a caveat.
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

/** A licence text the APK carries under `assets/`. */
data class LicenseText(val title: String, val assetPath: String)

/** Checked by LicensesTest against the modules `:coder` really resolves and against NOTICE. */
object Licenses {
    val entries: List<LicenseEntry> = listOf(
        LicenseEntry(
            LicenseGroup.KOTLIN, "Kotlin standard library", "2.4.21", "Apache-2.0", "https://kotlinlang.org",
            artifacts = listOf(
                "org.jetbrains.kotlin:kotlin-stdlib",
            ),
        ),
        LicenseEntry(
            LicenseGroup.KOTLIN, "JetBrains annotations", "23.0.0", "Apache-2.0", "https://github.com/JetBrains/java-annotations",
            artifacts = listOf(
                "org.jetbrains:annotations",
            ),
        ),
        LicenseEntry(
            LicenseGroup.KOTLIN, "kotlinx.coroutines", "1.11.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines",
            artifacts = listOf(
                "org.jetbrains.kotlinx:kotlinx-coroutines-android",
                "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm",
            ),
        ),
        LicenseEntry(
            LicenseGroup.KOTLIN, "kotlinx.serialization", "1.13.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization",
            artifacts = listOf(
                "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm",
                "org.jetbrains.kotlinx:kotlinx-serialization-json-jvm",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Jetpack Compose runtime", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose",
            artifacts = listOf(
                "androidx.compose.runtime:runtime-android",
                "androidx.compose.runtime:runtime-annotation-android",
                "androidx.compose.runtime:runtime-retain-android",
                "androidx.compose.runtime:runtime-saveable-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Jetpack Compose UI", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose",
            artifacts = listOf(
                "androidx.compose.ui:ui-android",
                "androidx.compose.ui:ui-geometry-android",
                "androidx.compose.ui:ui-graphics-android",
                "androidx.compose.ui:ui-text-android",
                "androidx.compose.ui:ui-tooling-preview-android",
                "androidx.compose.ui:ui-unit-android",
                "androidx.compose.ui:ui-util-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Jetpack Compose foundation", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose",
            artifacts = listOf(
                "androidx.compose.foundation:foundation-android",
                "androidx.compose.foundation:foundation-layout-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Jetpack Compose animation", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose",
            artifacts = listOf(
                "androidx.compose.animation:animation-android",
                "androidx.compose.animation:animation-core-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Jetpack Compose Material 3", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material3",
            artifacts = listOf(
                "androidx.compose.material3:material3-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Compose Material icons", "1.7.8", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material",
            artifacts = listOf(
                "androidx.compose.material:material-icons-core-android",
                "androidx.compose.material:material-icons-extended-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Compose Material ripple", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material",
            artifacts = listOf(
                "androidx.compose.material:material-ripple-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Jetpack Compose UI tooling", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose",
            artifacts = listOf(
                "androidx.compose.ui:ui-tooling-android",
                "androidx.compose.ui:ui-tooling-data-android",
            ),
            note = "debug build only",
        ),
        LicenseEntry(
            LicenseGroup.COMPOSE, "Compose UI test manifest", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose",
            artifacts = listOf(
                "androidx.compose.ui:ui-test-manifest",
            ),
            note = "debug build only",
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Activity", "1.13.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/activity",
            artifacts = listOf(
                "androidx.activity:activity",
                "androidx.activity:activity-compose",
                "androidx.activity:activity-ktx",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Annotation", "1.10.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/annotation",
            artifacts = listOf(
                "androidx.annotation:annotation-jvm",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Annotation Experimental", "1.4.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/annotation",
            artifacts = listOf(
                "androidx.annotation:annotation-experimental",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX AppCompat", "1.7.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/appcompat",
            artifacts = listOf(
                "androidx.appcompat:appcompat-resources",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Arch Core", "2.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/arch",
            artifacts = listOf(
                "androidx.arch.core:core-common",
                "androidx.arch.core:core-runtime",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Autofill", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/autofill",
            artifacts = listOf(
                "androidx.autofill:autofill",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Browser", "1.10.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/browser",
            artifacts = listOf(
                "androidx.browser:browser",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Collection", "1.5.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/collection",
            artifacts = listOf(
                "androidx.collection:collection-jvm",
                "androidx.collection:collection-ktx",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Concurrent Futures", "1.1.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/concurrent",
            artifacts = listOf(
                "androidx.concurrent:concurrent-futures",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Core", "1.18.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core",
            artifacts = listOf(
                "androidx.core:core",
                "androidx.core:core-ktx",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Core ViewTree", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core",
            artifacts = listOf(
                "androidx.core:core-viewtree",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX CustomView", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/customview",
            artifacts = listOf(
                "androidx.customview:customview-poolingcontainer",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX DocumentFile", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/documentfile",
            artifacts = listOf(
                "androidx.documentfile:documentfile",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX DynamicAnimation", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/dynamicanimation",
            artifacts = listOf(
                "androidx.dynamicanimation:dynamicanimation",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Emoji2", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/emoji2",
            artifacts = listOf(
                "androidx.emoji2:emoji2",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX ExifInterface", "1.4.2", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/exifinterface",
            artifacts = listOf(
                "androidx.exifinterface:exifinterface",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Graphics Path", "1.0.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/graphics",
            artifacts = listOf(
                "androidx.graphics:graphics-path",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Interpolator", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/interpolator",
            artifacts = listOf(
                "androidx.interpolator:interpolator",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Legacy Support Core Utils", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/legacy",
            artifacts = listOf(
                "androidx.legacy:legacy-support-core-utils",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Lifecycle", "2.9.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/lifecycle",
            artifacts = listOf(
                "androidx.lifecycle:lifecycle-common-java8",
                "androidx.lifecycle:lifecycle-common-jvm",
                "androidx.lifecycle:lifecycle-livedata",
                "androidx.lifecycle:lifecycle-livedata-core",
                "androidx.lifecycle:lifecycle-livedata-core-ktx",
                "androidx.lifecycle:lifecycle-process",
                "androidx.lifecycle:lifecycle-runtime-android",
                "androidx.lifecycle:lifecycle-runtime-compose-android",
                "androidx.lifecycle:lifecycle-runtime-ktx-android",
                "androidx.lifecycle:lifecycle-viewmodel",
                "androidx.lifecycle:lifecycle-viewmodel-android",
                "androidx.lifecycle:lifecycle-viewmodel-ktx",
                "androidx.lifecycle:lifecycle-viewmodel-savedstate-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Loader", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/loader",
            artifacts = listOf(
                "androidx.loader:loader",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX LocalBroadcastManager", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/localbroadcastmanager",
            artifacts = listOf(
                "androidx.localbroadcastmanager:localbroadcastmanager",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX NavigationEvent", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/navigationevent",
            artifacts = listOf(
                "androidx.navigationevent:navigationevent-android",
                "androidx.navigationevent:navigationevent-compose-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Print", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/print",
            artifacts = listOf(
                "androidx.print:print",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX ProfileInstaller", "1.4.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/profileinstaller",
            artifacts = listOf(
                "androidx.profileinstaller:profileinstaller",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX SavedState", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/savedstate",
            artifacts = listOf(
                "androidx.savedstate:savedstate-android",
                "androidx.savedstate:savedstate-compose-android",
                "androidx.savedstate:savedstate-ktx",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Startup", "1.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/startup",
            artifacts = listOf(
                "androidx.startup:startup-runtime",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Tracing", "1.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/tracing",
            artifacts = listOf(
                "androidx.tracing:tracing",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Transition", "1.6.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/transition",
            artifacts = listOf(
                "androidx.transition:transition",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX VectorDrawable", "1.1.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/vectordrawable",
            artifacts = listOf(
                "androidx.vectordrawable:vectordrawable",
                "androidx.vectordrawable:vectordrawable-animated",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX VersionedParcelable", "1.1.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/versionedparcelable",
            artifacts = listOf(
                "androidx.versionedparcelable:versionedparcelable",
            ),
        ),
        LicenseEntry(
            LicenseGroup.ANDROIDX, "AndroidX Window", "1.5.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/window",
            artifacts = listOf(
                "androidx.window:window",
                "androidx.window:window-core-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.NETWORKING, "OkHttp", "5.4.0", "Apache-2.0", "https://github.com/square/okhttp",
            artifacts = listOf(
                "com.squareup.okhttp3:okhttp-android",
            ),
        ),
        LicenseEntry(
            LicenseGroup.NETWORKING, "Okio", "3.17.0", "Apache-2.0", "https://github.com/square/okio",
            artifacts = listOf(
                "com.squareup.okio:okio-jvm",
            ),
        ),
        LicenseEntry(
            LicenseGroup.NETWORKING, "OkHttp public suffix database", "5.4.0", "Apache-2.0", "https://github.com/square/okhttp",
            shipsIn = "assets/PublicSuffixDatabase.list",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "apksig", "9.5.2", "Apache-2.0", "https://developer.android.com/tools/apksigner",
            artifacts = listOf(
                "com.android.tools.build:apksig",
            ),
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Coil image loading", "3.5.0", "Apache-2.0", "https://coil-kt.github.io/coil/",
            artifacts = listOf(
                "io.coil-kt.coil3:coil-android",
                "io.coil-kt.coil3:coil-compose-android",
                "io.coil-kt.coil3:coil-compose-core-android",
                "io.coil-kt.coil3:coil-core-android",
                "io.coil-kt.coil3:coil-network-core-android",
                "io.coil-kt.coil3:coil-network-okhttp-android",
                "io.coil-kt.coil3:coil-video",
            ),
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "JetBrains Mono Nerd Font Mono NL", "3.5.1", "OFL-1.1", "https://github.com/ryanoasis/nerd-fonts",
            shipsIn = "res/font/jetbrains_mono_nl_*.ttf",
            note = "eight weights",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Bricolage Grotesque", "1.001", "OFL-1.1", "https://github.com/ateliertriay/bricolage",
            shipsIn = "res/font/bricolage_grotesque.ttf",
            note = "one variable file",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Instrument Sans", "1.000", "OFL-1.1", "https://github.com/Instrument/instrument-sans",
            shipsIn = "res/font/instrument_sans*.ttf",
            note = "two variable files",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Accompanist DrawablePainter", "0.37.3", "Apache-2.0", "https://github.com/google/accompanist",
            artifacts = listOf(
                "com.google.accompanist:accompanist-drawablepainter",
            ),
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Guava listenablefuture", "1.0", "Apache-2.0", "https://github.com/google/guava",
            artifacts = listOf(
                "com.google.guava:listenablefuture",
            ),
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "JSpecify", "1.0.0", "Apache-2.0", "https://jspecify.dev/",
            artifacts = listOf(
                "org.jspecify:jspecify",
            ),
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "GitHub CLI", "2.108.0", "MIT", "https://github.com/cli/cli",
            shipsIn = "lib/arm64-v8a/libgh.so", note = "with the Go libraries it is built from; their licences ship in assets/gh-licences.txt",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "TinyASR", "82df8aaa266b", "Apache-2.0", "https://github.com/dkaraush/tinyasr",
            shipsIn = "lib/arm64-v8a/libopdvoice.so", note = "downloads its languages from Hugging Face when one is added",
        ),
        LicenseEntry(
            LicenseGroup.OTHER, "Rust standard library", "1.100.1", "Apache-2.0", "https://github.com/rust-lang/rust",
            shipsIn = "lib/arm64-v8a/libopdvoice.so", note = "part of TinyASR",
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
        LicenseText("SIL Open Font License 1.1: bundled fonts", "licenses/ofl-1.1.txt"),
    )
}
