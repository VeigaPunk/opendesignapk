package com.opdapk.licenses

/**
 * The families of open-source components the APK ships. The licence list is grouped in this order,
 * so a reader can move from the language runtime down through the UI stack to the support libraries.
 */
enum class LicenseGroup(val title: String) {
    KOTLIN("Kotlin"),
    COMPOSE("Compose"),
    ANDROIDX("AndroidX"),
    MEDIA("Media"),
    NETWORKING("Networking"),
    OTHER("Google and other"),
}

/**
 * One shipped component family: the name a reader recognises, the version of the artifact(s) the
 * APK resolves, the licence it is distributed under, and the project home page.
 */
data class LicenseEntry(
    val group: LicenseGroup,
    val name: String,
    val version: String,
    val license: String,
    val url: String,
)

object Licenses {
    /**
     * Every component family the release runtime classpath resolves to, verified against the
     * artifact list of `:app` rather than against the declared dependencies. Two entries are not
     * Apache-2.0: the Checker Framework qualifiers are MIT, and the Protobuf runtime shaded into
     * DataStore's preferences artifact is BSD-3-Clause.
     */
    val entries: List<LicenseEntry> = listOf(
        // Kotlin
        LicenseEntry(LicenseGroup.KOTLIN, "Kotlin standard library", "2.4.21", "Apache-2.0", "https://kotlinlang.org"),
        LicenseEntry(LicenseGroup.KOTLIN, "JetBrains annotations", "23.0.0", "Apache-2.0", "https://github.com/JetBrains/java-annotations"),
        LicenseEntry(LicenseGroup.KOTLIN, "kotlinx.coroutines", "1.11.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines"),
        LicenseEntry(LicenseGroup.KOTLIN, "kotlinx.serialization", "1.13.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization"),
        LicenseEntry(LicenseGroup.KOTLIN, "kotlinx.atomicfu", "0.28.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.atomicfu"),

        // Compose
        LicenseEntry(LicenseGroup.COMPOSE, "Jetpack Compose runtime", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose"),
        LicenseEntry(LicenseGroup.COMPOSE, "Jetpack Compose UI", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose"),
        LicenseEntry(LicenseGroup.COMPOSE, "Jetpack Compose foundation", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose"),
        LicenseEntry(LicenseGroup.COMPOSE, "Jetpack Compose animation", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose"),
        LicenseEntry(LicenseGroup.COMPOSE, "Jetpack Compose Material 3", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material3"),
        LicenseEntry(LicenseGroup.COMPOSE, "Material 3 adaptive", "1.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material3-adaptive"),
        LicenseEntry(LicenseGroup.COMPOSE, "Material 3 adaptive navigation suite", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material3"),
        LicenseEntry(LicenseGroup.COMPOSE, "Compose Material icons", "1.7.8", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material"),
        LicenseEntry(LicenseGroup.COMPOSE, "Compose Material ripple", "1.11.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material"),
        LicenseEntry(LicenseGroup.COMPOSE, "Compose Multiplatform runtime, UI, foundation and animation", "1.11.1", "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform"),
        LicenseEntry(LicenseGroup.COMPOSE, "Compose Multiplatform lifecycle", "2.9.6", "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform"),
        LicenseEntry(LicenseGroup.COMPOSE, "Compose Multiplatform saved state", "1.3.6", "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform"),

        // AndroidX
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Activity", "1.13.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/activity"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Annotation", "1.10.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/annotation"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Annotation Experimental", "1.5.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/annotation"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX AppCompat", "1.7.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/appcompat"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Arch Core", "2.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/arch"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Autofill", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/autofill"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Browser", "1.10.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/browser"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX CameraX", "1.7.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/camera"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Collection", "1.6.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/collection"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Concurrent Futures", "1.1.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/concurrent"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Core", "1.18.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Core Backported Fixes", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Core ViewTree", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX SplashScreen", "1.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX CursorAdapter", "1.0.0", "Apache-2.0", "https://developer.android.com/reference/androidx/cursoradapter/widget/CursorAdapter"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX CustomView", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/customview"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX DataStore", "1.3.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/datastore"),
        LicenseEntry(LicenseGroup.ANDROIDX, "Protocol Buffers runtime (bundled by DataStore preferences)", "1.3.0", "BSD-3-Clause", "https://github.com/protocolbuffers/protobuf"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX DocumentFile", "1.1.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/documentfile"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX DrawerLayout", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/drawerlayout"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX DynamicAnimation", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/dynamicanimation"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Emoji2", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/emoji2"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX ExifInterface", "1.4.2", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/exifinterface"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Fragment", "1.5.4", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/fragment"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Graphics Path", "1.0.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/graphics"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Interpolator", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/interpolator"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Legacy Support Core Utils", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/legacy"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Lifecycle", "2.10.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/lifecycle"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Loader", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/loader"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX LocalBroadcastManager", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/localbroadcastmanager"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Navigation", "2.9.8", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/navigation"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX NavigationEvent", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/navigationevent"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Print", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/print"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX ProfileInstaller", "1.4.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/profileinstaller"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX RecyclerView", "1.3.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/recyclerview"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Resource Inspection Annotation", "1.0.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/resourceinspection"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Room", "2.7.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/room"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX SavedState", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/savedstate"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX SQLite", "2.5.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/sqlite"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Startup", "1.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/startup"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Tracing", "2.0.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/tracing"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Transition", "1.6.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/transition"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX VectorDrawable", "1.1.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/vectordrawable"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX VersionedParcelable", "1.1.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/versionedparcelable"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX ViewPager", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/viewpager"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX WebKit", "1.18.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/webkit"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX Window", "1.5.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/window"),
        LicenseEntry(LicenseGroup.ANDROIDX, "AndroidX WorkManager", "2.12.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/work"),

        // Media
        LicenseEntry(LicenseGroup.MEDIA, "Media3 ExoPlayer, UI and data sources", "1.11.1", "Apache-2.0", "https://developer.android.com/media/media3"),
        LicenseEntry(LicenseGroup.MEDIA, "Coil image loading", "3.5.0", "Apache-2.0", "https://coil-kt.github.io/coil/"),

        // Networking
        LicenseEntry(LicenseGroup.NETWORKING, "OkHttp and OkHttp SSE", "5.4.0", "Apache-2.0", "https://github.com/square/okhttp"),
        LicenseEntry(LicenseGroup.NETWORKING, "Okio", "3.17.0", "Apache-2.0", "https://github.com/square/okio"),

        // Google and other
        LicenseEntry(LicenseGroup.OTHER, "ZXing core", "3.5.4", "Apache-2.0", "https://github.com/zxing/zxing"),
        LicenseEntry(LicenseGroup.OTHER, "Accompanist DrawablePainter", "0.37.3", "Apache-2.0", "https://github.com/google/accompanist"),
        LicenseEntry(LicenseGroup.OTHER, "Guava", "33.3.1-android", "Apache-2.0", "https://github.com/google/guava"),
        LicenseEntry(LicenseGroup.OTHER, "Guava failureaccess", "1.0.2", "Apache-2.0", "https://github.com/google/guava"),
        LicenseEntry(LicenseGroup.OTHER, "Guava listenablefuture", "9999.0-empty-to-avoid-conflict-with-guava", "Apache-2.0", "https://github.com/google/guava"),
        LicenseEntry(LicenseGroup.OTHER, "Dagger", "2.59", "Apache-2.0", "https://github.com/google/dagger"),
        LicenseEntry(LicenseGroup.OTHER, "AutoValue annotations", "1.6.3", "Apache-2.0", "https://github.com/google/auto"),
        LicenseEntry(LicenseGroup.OTHER, "Error Prone annotations", "2.28.0", "Apache-2.0", "https://github.com/google/error-prone"),
        LicenseEntry(LicenseGroup.OTHER, "JSR-305 annotations", "3.0.2", "Apache-2.0", "https://code.google.com/archive/p/jsr-305/"),
        LicenseEntry(LicenseGroup.OTHER, "J2ObjC annotations", "3.0.0", "Apache-2.0", "https://github.com/google/j2objc"),
        LicenseEntry(LicenseGroup.OTHER, "Checker Framework qualifiers", "3.43.0", "MIT", "https://checkerframework.org/"),
        LicenseEntry(LicenseGroup.OTHER, "JSpecify", "1.0.0", "Apache-2.0", "https://jspecify.dev/"),
        LicenseEntry(LicenseGroup.OTHER, "Jakarta Inject", "2.0.1", "Apache-2.0", "https://github.com/jakartaee/inject"),
        LicenseEntry(LicenseGroup.OTHER, "javax.inject", "1", "Apache-2.0", "https://github.com/javax-inject/javax-inject"),
    )

    /** The BSD-licensed component, singled out by the screen so the notice has an owner. */
    val protobufEntry: LicenseEntry =
        entries.first { it.license == "BSD-3-Clause" }

    /** The three-clause BSD text, kept verbatim because the APK carries a BSD-licensed component. */
    val protobufNotice: String = """
        Copyright 2008 Google Inc.  All rights reserved.

        Redistribution and use in source and binary forms, with or without modification, are
        permitted provided that the following conditions are met:

            1. Redistributions of source code must retain the above copyright notice, this list of
               conditions and the following disclaimer.
            2. Redistributions in binary form must reproduce the above copyright notice, this list
               of conditions and the following disclaimer in the documentation and/or other
               materials provided with the distribution.
            3. Neither the name of Google Inc. nor the names of its contributors may be used to
               endorse or promote products derived from this software without specific prior
               written permission.

        THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS
        OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
        MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
        COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
        EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
        SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION)
        HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR
        TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE,
        EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
    """.trimIndent()
}
