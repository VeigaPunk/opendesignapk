package com.opdapk.licenses

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private data class Expected(
    val artifacts: List<String>,
    val license: String,
    val url: String,
)

/**
 * The licence screen is only honest if its data matches what the APK really ships. The fixture below
 * is the resolved release runtime classpath of `:app` (248 artifacts), so deleting an entry, dropping
 * a component, or changing a licence or project page makes this test fail.
 */
class LicensesTest {

    @Test
    fun everyProjectPageIsPlainHttps() {
        Licenses.entries.forEach { entry ->
            assertTrue("${entry.name}: ${entry.url}", entry.url.startsWith("https://"))
            val uri = runCatching { URI(entry.url) }.getOrNull()
            assertTrue("${entry.name}: unparsable project page ${entry.url}", uri != null)
            assertEquals("${entry.name}: scheme", "https", uri!!.scheme)
            assertFalse("${entry.name}: project page has no host", uri.host.isNullOrBlank())
        }
    }

    @Test
    fun everyLicenceIsOneOfTheKnownNames() {
        val known = setOf("Apache-2.0", "BSD-3-Clause", "MIT")
        Licenses.entries.forEach { entry ->
            assertTrue("${entry.name}: unknown licence ${entry.license}", entry.license in known)
        }
        assertEquals("all three licences ship", known, Licenses.entries.map { it.license }.toSet())
    }

    @Test
    fun entriesCoverExactlyTheResolvedComponentGraph() {
        val resolved = resolvedArtifacts()
        assertEquals("the resolved graph fixture must keep all 248 artifacts", 248, resolved.size)

        val entries = Licenses.entries
        assertEquals(
            "entry names must be unique",
            entries.size,
            entries.map { it.name }.toSet().size,
        )
        assertEquals(
            "every entry needs an expectation and vice versa",
            expected.keys,
            entries.map { it.name }.toSet(),
        )

        val claimed = mutableSetOf<String>()
        entries.forEach { entry ->
            val expectation = expected.getValue(entry.name)
            assertTrue("${entry.name}: no shipped component mapped", expectation.artifacts.isNotEmpty())
            expectation.artifacts.forEach { coordinate ->
                assertTrue(
                    "${entry.name} claims $coordinate, which the release runtime classpath does not resolve",
                    coordinate in resolved,
                )
                assertEquals("${entry.name}: version", resolved.getValue(coordinate), entry.version)
                claimed += coordinate
            }
        }

        // BOMs are version constraints only; they ship no code and need no line of their own.
        val nonRuntime = setOf(
            "androidx.compose:compose-bom",
            "org.jetbrains.kotlinx:kotlinx-coroutines-bom",
            "org.jetbrains.kotlinx:kotlinx-serialization-bom",
        )
        assertEquals(
            "every shipped component needs a line",
            resolved.keys - nonRuntime,
            claimed,
        )
    }

    @Test
    fun theComponentsReadersExpectArePresent() {
        val claimed = expected.values.flatMap { it.artifacts }.toSet()
        val required = listOf(
            "org.jetbrains.kotlin:kotlin-stdlib",
            "com.squareup.okio:okio",
            "com.google.guava:guava",
            "com.google.dagger:dagger",
            "com.google.accompanist:accompanist-drawablepainter",
            "org.checkerframework:checker-qual",
            "androidx.datastore:datastore-preferences-external-protobuf",
            "com.google.zxing:core",
            "androidx.media3:media3-exoplayer",
            "io.coil-kt.coil3:coil",
            "androidx.camera:camera-camera2",
            "androidx.room:room-runtime",
            "org.jspecify:jspecify",
            "org.jetbrains.kotlinx:atomicfu",
            "org.jetbrains.kotlinx:kotlinx-coroutines-core",
            "org.jetbrains.kotlinx:kotlinx-serialization-json",
            "com.squareup.okhttp3:okhttp",
            "androidx.lifecycle:lifecycle-runtime-compose",
            "androidx.compose.runtime:runtime",
            "androidx.compose.ui:ui",
            "androidx.compose.foundation:foundation",
            "androidx.compose.material3:material3",
        )
        required.forEach { coordinate ->
            assertTrue("$coordinate ships but has no licence line", coordinate in claimed)
        }
    }

    @Test
    fun licencesAndProjectPagesAreTheOnesWeVerified() {
        Licenses.entries.forEach { entry ->
            val expectation = expected.getValue(entry.name)
            assertEquals("${entry.name}: licence", expectation.license, entry.license)
            assertEquals("${entry.name}: project page", expectation.url, entry.url)
        }
    }

    @Test
    fun theListStaysGroupedForTheScreen() {
        val groups = Licenses.entries.map { it.group }
        assertEquals("groups must not interleave", groups, groups.sortedBy { it.ordinal })
        assertEquals(
            "the screen shows every group",
            LicenseGroup.entries.toSet(),
            groups.toSet(),
        )
    }

    @Test
    fun theBsdNoticeBelongsToTheProtobufEntry() {
        val bsd = Licenses.entries.single { it.license == "BSD-3-Clause" }
        assertEquals(Licenses.protobufEntry, bsd)
        assertTrue(Licenses.protobufNotice.contains("Redistribution and use in source and binary forms"))
        assertTrue(bsd.name.contains("Protocol Buffers"))
    }

    private companion object {
        private val resolved: Map<String, String> = RESOLVED_ARTIFACTS
            .trimIndent()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .associate { line ->
                val version = line.substringAfterLast(':')
                line.substringBeforeLast(':') to version
            }

        private fun resolvedArtifacts(): Map<String, String> = resolved
    }
}

private val expected: Map<String, Expected> = mapOf(
        // Kotlin
        "Kotlin standard library" to Expected(
            artifacts = listOf("org.jetbrains.kotlin:kotlin-stdlib", "org.jetbrains.kotlin:kotlin-stdlib-common"),
            license = "Apache-2.0",
            url = "https://kotlinlang.org",
        ),
        "JetBrains annotations" to Expected(
            artifacts = listOf("org.jetbrains:annotations"),
            license = "Apache-2.0",
            url = "https://github.com/JetBrains/java-annotations",
        ),
        "kotlinx.coroutines" to Expected(
            artifacts = listOf("org.jetbrains.kotlinx:kotlinx-coroutines-core", "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm", "org.jetbrains.kotlinx:kotlinx-coroutines-android", "org.jetbrains.kotlinx:kotlinx-coroutines-guava"),
            license = "Apache-2.0",
            url = "https://github.com/Kotlin/kotlinx.coroutines",
        ),
        "kotlinx.serialization" to Expected(
            artifacts = listOf("org.jetbrains.kotlinx:kotlinx-serialization-core", "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm", "org.jetbrains.kotlinx:kotlinx-serialization-json", "org.jetbrains.kotlinx:kotlinx-serialization-json-jvm"),
            license = "Apache-2.0",
            url = "https://github.com/Kotlin/kotlinx.serialization",
        ),
        "kotlinx.atomicfu" to Expected(
            artifacts = listOf("org.jetbrains.kotlinx:atomicfu", "org.jetbrains.kotlinx:atomicfu-jvm"),
            license = "Apache-2.0",
            url = "https://github.com/Kotlin/kotlinx.atomicfu",
        ),
        // Compose
        "Jetpack Compose runtime" to Expected(
            artifacts = listOf("androidx.compose.runtime:runtime", "androidx.compose.runtime:runtime-android", "androidx.compose.runtime:runtime-annotation", "androidx.compose.runtime:runtime-annotation-android", "androidx.compose.runtime:runtime-retain", "androidx.compose.runtime:runtime-retain-android", "androidx.compose.runtime:runtime-saveable", "androidx.compose.runtime:runtime-saveable-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose",
        ),
        "Jetpack Compose UI" to Expected(
            artifacts = listOf("androidx.compose.ui:ui", "androidx.compose.ui:ui-android", "androidx.compose.ui:ui-geometry", "androidx.compose.ui:ui-geometry-android", "androidx.compose.ui:ui-graphics", "androidx.compose.ui:ui-graphics-android", "androidx.compose.ui:ui-text", "androidx.compose.ui:ui-text-android", "androidx.compose.ui:ui-tooling-preview", "androidx.compose.ui:ui-tooling-preview-android", "androidx.compose.ui:ui-unit", "androidx.compose.ui:ui-unit-android", "androidx.compose.ui:ui-util", "androidx.compose.ui:ui-util-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose",
        ),
        "Jetpack Compose foundation" to Expected(
            artifacts = listOf("androidx.compose.foundation:foundation", "androidx.compose.foundation:foundation-android", "androidx.compose.foundation:foundation-layout", "androidx.compose.foundation:foundation-layout-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose",
        ),
        "Jetpack Compose animation" to Expected(
            artifacts = listOf("androidx.compose.animation:animation", "androidx.compose.animation:animation-android", "androidx.compose.animation:animation-core", "androidx.compose.animation:animation-core-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose",
        ),
        "Jetpack Compose Material 3" to Expected(
            artifacts = listOf("androidx.compose.material3:material3", "androidx.compose.material3:material3-android", "androidx.compose.material3:material3-window-size-class", "androidx.compose.material3:material3-window-size-class-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose-material3",
        ),
        "Material 3 adaptive" to Expected(
            artifacts = listOf("androidx.compose.material3.adaptive:adaptive", "androidx.compose.material3.adaptive:adaptive-android", "androidx.compose.material3.adaptive:adaptive-layout", "androidx.compose.material3.adaptive:adaptive-layout-android", "androidx.compose.material3.adaptive:adaptive-navigation", "androidx.compose.material3.adaptive:adaptive-navigation-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose-material3-adaptive",
        ),
        "Material 3 adaptive navigation suite" to Expected(
            artifacts = listOf("androidx.compose.material3:material3-adaptive-navigation-suite", "androidx.compose.material3:material3-adaptive-navigation-suite-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose-material3",
        ),
        "Compose Material icons" to Expected(
            artifacts = listOf("androidx.compose.material:material-icons-core", "androidx.compose.material:material-icons-core-android", "androidx.compose.material:material-icons-extended", "androidx.compose.material:material-icons-extended-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose-material",
        ),
        "Compose Material ripple" to Expected(
            artifacts = listOf("androidx.compose.material:material-ripple", "androidx.compose.material:material-ripple-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/compose-material",
        ),
        "Compose Multiplatform runtime, UI, foundation and animation" to Expected(
            artifacts = listOf("org.jetbrains.compose.runtime:runtime", "org.jetbrains.compose.runtime:runtime-saveable", "org.jetbrains.compose.ui:ui", "org.jetbrains.compose.ui:ui-geometry", "org.jetbrains.compose.ui:ui-graphics", "org.jetbrains.compose.ui:ui-text", "org.jetbrains.compose.ui:ui-unit", "org.jetbrains.compose.ui:ui-util", "org.jetbrains.compose.foundation:foundation", "org.jetbrains.compose.foundation:foundation-layout", "org.jetbrains.compose.animation:animation", "org.jetbrains.compose.animation:animation-core"),
            license = "Apache-2.0",
            url = "https://github.com/JetBrains/compose-multiplatform",
        ),
        "Compose Multiplatform lifecycle" to Expected(
            artifacts = listOf("org.jetbrains.androidx.lifecycle:lifecycle-common", "org.jetbrains.androidx.lifecycle:lifecycle-runtime", "org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose", "org.jetbrains.androidx.lifecycle:lifecycle-viewmodel", "org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-savedstate"),
            license = "Apache-2.0",
            url = "https://github.com/JetBrains/compose-multiplatform",
        ),
        "Compose Multiplatform saved state" to Expected(
            artifacts = listOf("org.jetbrains.androidx.savedstate:savedstate", "org.jetbrains.androidx.savedstate:savedstate-compose"),
            license = "Apache-2.0",
            url = "https://github.com/JetBrains/compose-multiplatform",
        ),
        // AndroidX
        "AndroidX Activity" to Expected(
            artifacts = listOf("androidx.activity:activity", "androidx.activity:activity-compose", "androidx.activity:activity-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/activity",
        ),
        "AndroidX Annotation" to Expected(
            artifacts = listOf("androidx.annotation:annotation", "androidx.annotation:annotation-jvm"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/annotation",
        ),
        "AndroidX Annotation Experimental" to Expected(
            artifacts = listOf("androidx.annotation:annotation-experimental"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/annotation",
        ),
        "AndroidX AppCompat" to Expected(
            artifacts = listOf("androidx.appcompat:appcompat", "androidx.appcompat:appcompat-resources"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/appcompat",
        ),
        "AndroidX Arch Core" to Expected(
            artifacts = listOf("androidx.arch.core:core-common", "androidx.arch.core:core-runtime"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/arch",
        ),
        "AndroidX Autofill" to Expected(
            artifacts = listOf("androidx.autofill:autofill"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/autofill",
        ),
        "AndroidX Browser" to Expected(
            artifacts = listOf("androidx.browser:browser"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/browser",
        ),
        "AndroidX CameraX" to Expected(
            artifacts = listOf("androidx.camera.featurecombinationquery:featurecombinationquery", "androidx.camera.viewfinder:viewfinder-core", "androidx.camera.viewfinder:viewfinder-compose", "androidx.camera:camera-camera2", "androidx.camera:camera-camera2-pipe", "androidx.camera:camera-common", "androidx.camera:camera-compose", "androidx.camera:camera-core", "androidx.camera:camera-lifecycle", "androidx.camera:camera-video", "androidx.camera:camera-view"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/camera",
        ),
        "AndroidX Collection" to Expected(
            artifacts = listOf("androidx.collection:collection", "androidx.collection:collection-jvm", "androidx.collection:collection-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/collection",
        ),
        "AndroidX Concurrent Futures" to Expected(
            artifacts = listOf("androidx.concurrent:concurrent-futures", "androidx.concurrent:concurrent-futures-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/concurrent",
        ),
        "AndroidX Core" to Expected(
            artifacts = listOf("androidx.core:core", "androidx.core:core-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/core",
        ),
        "AndroidX Core Backported Fixes" to Expected(
            artifacts = listOf("androidx.core:core-backported-fixes"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/core",
        ),
        "AndroidX Core ViewTree" to Expected(
            artifacts = listOf("androidx.core:core-viewtree"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/core",
        ),
        "AndroidX SplashScreen" to Expected(
            artifacts = listOf("androidx.core:core-splashscreen"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/core",
        ),
        "AndroidX CursorAdapter" to Expected(
            artifacts = listOf("androidx.cursoradapter:cursoradapter"),
            license = "Apache-2.0",
            url = "https://developer.android.com/reference/androidx/cursoradapter/widget/CursorAdapter",
        ),
        "AndroidX CustomView" to Expected(
            artifacts = listOf("androidx.customview:customview", "androidx.customview:customview-poolingcontainer"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/customview",
        ),
        "AndroidX DataStore" to Expected(
            artifacts = listOf("androidx.datastore:datastore", "androidx.datastore:datastore-android", "androidx.datastore:datastore-core", "androidx.datastore:datastore-core-android", "androidx.datastore:datastore-core-okio", "androidx.datastore:datastore-core-okio-jvm", "androidx.datastore:datastore-preferences", "androidx.datastore:datastore-preferences-android", "androidx.datastore:datastore-preferences-core", "androidx.datastore:datastore-preferences-core-android", "androidx.datastore:datastore-preferences-proto"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/datastore",
        ),
        "Protocol Buffers runtime (bundled by DataStore preferences)" to Expected(
            artifacts = listOf("androidx.datastore:datastore-preferences-external-protobuf"),
            license = "BSD-3-Clause",
            url = "https://github.com/protocolbuffers/protobuf",
        ),
        "AndroidX DocumentFile" to Expected(
            artifacts = listOf("androidx.documentfile:documentfile"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/documentfile",
        ),
        "AndroidX DrawerLayout" to Expected(
            artifacts = listOf("androidx.drawerlayout:drawerlayout"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/drawerlayout",
        ),
        "AndroidX DynamicAnimation" to Expected(
            artifacts = listOf("androidx.dynamicanimation:dynamicanimation"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/dynamicanimation",
        ),
        "AndroidX Emoji2" to Expected(
            artifacts = listOf("androidx.emoji2:emoji2", "androidx.emoji2:emoji2-views-helper"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/emoji2",
        ),
        "AndroidX ExifInterface" to Expected(
            artifacts = listOf("androidx.exifinterface:exifinterface"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/exifinterface",
        ),
        "AndroidX Fragment" to Expected(
            artifacts = listOf("androidx.fragment:fragment"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/fragment",
        ),
        "AndroidX Graphics Path" to Expected(
            artifacts = listOf("androidx.graphics:graphics-path"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/graphics",
        ),
        "AndroidX Interpolator" to Expected(
            artifacts = listOf("androidx.interpolator:interpolator"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/interpolator",
        ),
        "AndroidX Legacy Support Core Utils" to Expected(
            artifacts = listOf("androidx.legacy:legacy-support-core-utils"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/legacy",
        ),
        "AndroidX Lifecycle" to Expected(
            artifacts = listOf("androidx.lifecycle:lifecycle-common", "androidx.lifecycle:lifecycle-common-jvm", "androidx.lifecycle:lifecycle-common-java8", "androidx.lifecycle:lifecycle-livedata", "androidx.lifecycle:lifecycle-livedata-core", "androidx.lifecycle:lifecycle-livedata-core-ktx", "androidx.lifecycle:lifecycle-process", "androidx.lifecycle:lifecycle-runtime", "androidx.lifecycle:lifecycle-runtime-android", "androidx.lifecycle:lifecycle-runtime-compose", "androidx.lifecycle:lifecycle-runtime-compose-android", "androidx.lifecycle:lifecycle-runtime-ktx", "androidx.lifecycle:lifecycle-runtime-ktx-android", "androidx.lifecycle:lifecycle-service", "androidx.lifecycle:lifecycle-viewmodel", "androidx.lifecycle:lifecycle-viewmodel-android", "androidx.lifecycle:lifecycle-viewmodel-compose", "androidx.lifecycle:lifecycle-viewmodel-compose-android", "androidx.lifecycle:lifecycle-viewmodel-ktx", "androidx.lifecycle:lifecycle-viewmodel-savedstate", "androidx.lifecycle:lifecycle-viewmodel-savedstate-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/lifecycle",
        ),
        "AndroidX Loader" to Expected(
            artifacts = listOf("androidx.loader:loader"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/loader",
        ),
        "AndroidX LocalBroadcastManager" to Expected(
            artifacts = listOf("androidx.localbroadcastmanager:localbroadcastmanager"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/localbroadcastmanager",
        ),
        "AndroidX Navigation" to Expected(
            artifacts = listOf("androidx.navigation:navigation-common", "androidx.navigation:navigation-common-android", "androidx.navigation:navigation-compose", "androidx.navigation:navigation-compose-android", "androidx.navigation:navigation-runtime", "androidx.navigation:navigation-runtime-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/navigation",
        ),
        "AndroidX NavigationEvent" to Expected(
            artifacts = listOf("androidx.navigationevent:navigationevent", "androidx.navigationevent:navigationevent-android", "androidx.navigationevent:navigationevent-compose", "androidx.navigationevent:navigationevent-compose-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/navigationevent",
        ),
        "AndroidX Print" to Expected(
            artifacts = listOf("androidx.print:print"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/print",
        ),
        "AndroidX ProfileInstaller" to Expected(
            artifacts = listOf("androidx.profileinstaller:profileinstaller"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/profileinstaller",
        ),
        "AndroidX RecyclerView" to Expected(
            artifacts = listOf("androidx.recyclerview:recyclerview"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/recyclerview",
        ),
        "AndroidX Resource Inspection Annotation" to Expected(
            artifacts = listOf("androidx.resourceinspection:resourceinspection-annotation"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/resourceinspection",
        ),
        "AndroidX Room" to Expected(
            artifacts = listOf("androidx.room:room-common", "androidx.room:room-common-jvm", "androidx.room:room-runtime", "androidx.room:room-runtime-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/room",
        ),
        "AndroidX SavedState" to Expected(
            artifacts = listOf("androidx.savedstate:savedstate", "androidx.savedstate:savedstate-android", "androidx.savedstate:savedstate-compose", "androidx.savedstate:savedstate-compose-android", "androidx.savedstate:savedstate-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/savedstate",
        ),
        "AndroidX SQLite" to Expected(
            artifacts = listOf("androidx.sqlite:sqlite", "androidx.sqlite:sqlite-android", "androidx.sqlite:sqlite-framework", "androidx.sqlite:sqlite-framework-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/sqlite",
        ),
        "AndroidX Startup" to Expected(
            artifacts = listOf("androidx.startup:startup-runtime"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/startup",
        ),
        "AndroidX Tracing" to Expected(
            artifacts = listOf("androidx.tracing:tracing", "androidx.tracing:tracing-android", "androidx.tracing:tracing-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/tracing",
        ),
        "AndroidX Transition" to Expected(
            artifacts = listOf("androidx.transition:transition"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/transition",
        ),
        "AndroidX VectorDrawable" to Expected(
            artifacts = listOf("androidx.vectordrawable:vectordrawable", "androidx.vectordrawable:vectordrawable-animated"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/vectordrawable",
        ),
        "AndroidX VersionedParcelable" to Expected(
            artifacts = listOf("androidx.versionedparcelable:versionedparcelable"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/versionedparcelable",
        ),
        "AndroidX ViewPager" to Expected(
            artifacts = listOf("androidx.viewpager:viewpager"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/viewpager",
        ),
        "AndroidX WebKit" to Expected(
            artifacts = listOf("androidx.webkit:webkit"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/webkit",
        ),
        "AndroidX Window" to Expected(
            artifacts = listOf("androidx.window:window", "androidx.window:window-core", "androidx.window:window-core-android"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/window",
        ),
        "AndroidX WorkManager" to Expected(
            artifacts = listOf("androidx.work:work-runtime", "androidx.work:work-runtime-ktx"),
            license = "Apache-2.0",
            url = "https://developer.android.com/jetpack/androidx/releases/work",
        ),
        // Media
        "Media3 ExoPlayer, UI and data sources" to Expected(
            artifacts = listOf("androidx.media3:media3-common", "androidx.media3:media3-container", "androidx.media3:media3-database", "androidx.media3:media3-datasource", "androidx.media3:media3-datasource-okhttp", "androidx.media3:media3-decoder", "androidx.media3:media3-exoplayer", "androidx.media3:media3-extractor", "androidx.media3:media3-muxer", "androidx.media3:media3-ui"),
            license = "Apache-2.0",
            url = "https://developer.android.com/media/media3",
        ),
        "Coil image loading" to Expected(
            artifacts = listOf("io.coil-kt.coil3:coil", "io.coil-kt.coil3:coil-android", "io.coil-kt.coil3:coil-core", "io.coil-kt.coil3:coil-core-android", "io.coil-kt.coil3:coil-compose", "io.coil-kt.coil3:coil-compose-android", "io.coil-kt.coil3:coil-compose-core", "io.coil-kt.coil3:coil-compose-core-android", "io.coil-kt.coil3:coil-network-core", "io.coil-kt.coil3:coil-network-core-android", "io.coil-kt.coil3:coil-network-okhttp", "io.coil-kt.coil3:coil-network-okhttp-android", "io.coil-kt.coil3:coil-video"),
            license = "Apache-2.0",
            url = "https://coil-kt.github.io/coil/",
        ),
        // Networking
        "OkHttp and OkHttp SSE" to Expected(
            artifacts = listOf("com.squareup.okhttp3:okhttp", "com.squareup.okhttp3:okhttp-android", "com.squareup.okhttp3:okhttp-sse"),
            license = "Apache-2.0",
            url = "https://github.com/square/okhttp",
        ),
        "Okio" to Expected(
            artifacts = listOf("com.squareup.okio:okio", "com.squareup.okio:okio-jvm"),
            license = "Apache-2.0",
            url = "https://github.com/square/okio",
        ),
        // Google and other
        "ZXing core" to Expected(
            artifacts = listOf("com.google.zxing:core"),
            license = "Apache-2.0",
            url = "https://github.com/zxing/zxing",
        ),
        "Accompanist DrawablePainter" to Expected(
            artifacts = listOf("com.google.accompanist:accompanist-drawablepainter"),
            license = "Apache-2.0",
            url = "https://github.com/google/accompanist",
        ),
        "Guava" to Expected(
            artifacts = listOf("com.google.guava:guava"),
            license = "Apache-2.0",
            url = "https://github.com/google/guava",
        ),
        "Guava failureaccess" to Expected(
            artifacts = listOf("com.google.guava:failureaccess"),
            license = "Apache-2.0",
            url = "https://github.com/google/guava",
        ),
        "Guava listenablefuture" to Expected(
            artifacts = listOf("com.google.guava:listenablefuture"),
            license = "Apache-2.0",
            url = "https://github.com/google/guava",
        ),
        "Dagger" to Expected(
            artifacts = listOf("com.google.dagger:dagger"),
            license = "Apache-2.0",
            url = "https://github.com/google/dagger",
        ),
        "AutoValue annotations" to Expected(
            artifacts = listOf("com.google.auto.value:auto-value-annotations"),
            license = "Apache-2.0",
            url = "https://github.com/google/auto",
        ),
        "Error Prone annotations" to Expected(
            artifacts = listOf("com.google.errorprone:error_prone_annotations"),
            license = "Apache-2.0",
            url = "https://github.com/google/error-prone",
        ),
        "JSR-305 annotations" to Expected(
            artifacts = listOf("com.google.code.findbugs:jsr305"),
            license = "Apache-2.0",
            url = "https://code.google.com/archive/p/jsr-305/",
        ),
        "J2ObjC annotations" to Expected(
            artifacts = listOf("com.google.j2objc:j2objc-annotations"),
            license = "Apache-2.0",
            url = "https://github.com/google/j2objc",
        ),
        "Checker Framework qualifiers" to Expected(
            artifacts = listOf("org.checkerframework:checker-qual"),
            license = "MIT",
            url = "https://checkerframework.org/",
        ),
        "JSpecify" to Expected(
            artifacts = listOf("org.jspecify:jspecify"),
            license = "Apache-2.0",
            url = "https://jspecify.dev/",
        ),
        "Jakarta Inject" to Expected(
            artifacts = listOf("jakarta.inject:jakarta.inject-api"),
            license = "Apache-2.0",
            url = "https://github.com/jakartaee/inject",
        ),
        "javax.inject" to Expected(
            artifacts = listOf("javax.inject:javax.inject"),
            license = "Apache-2.0",
            url = "https://github.com/javax-inject/javax-inject",
        ),
)

private val RESOLVED_ARTIFACTS = """
androidx.activity:activity-compose:1.13.0
androidx.activity:activity-ktx:1.13.0
androidx.activity:activity:1.13.0
androidx.annotation:annotation-experimental:1.5.1
androidx.annotation:annotation-jvm:1.10.0
androidx.annotation:annotation:1.10.0
androidx.appcompat:appcompat-resources:1.7.1
androidx.appcompat:appcompat:1.7.1
androidx.arch.core:core-common:2.2.0
androidx.arch.core:core-runtime:2.2.0
androidx.autofill:autofill:1.0.0
androidx.browser:browser:1.10.0
androidx.camera.featurecombinationquery:featurecombinationquery:1.7.0
androidx.camera.viewfinder:viewfinder-compose:1.7.0
androidx.camera.viewfinder:viewfinder-core:1.7.0
androidx.camera:camera-camera2-pipe:1.7.0
androidx.camera:camera-camera2:1.7.0
androidx.camera:camera-common:1.7.0
androidx.camera:camera-compose:1.7.0
androidx.camera:camera-core:1.7.0
androidx.camera:camera-lifecycle:1.7.0
androidx.camera:camera-video:1.7.0
androidx.camera:camera-view:1.7.0
androidx.collection:collection-jvm:1.6.0
androidx.collection:collection-ktx:1.6.0
androidx.collection:collection:1.6.0
androidx.compose.animation:animation-android:1.11.4
androidx.compose.animation:animation-core-android:1.11.4
androidx.compose.animation:animation-core:1.11.4
androidx.compose.animation:animation:1.11.4
androidx.compose.foundation:foundation-android:1.11.4
androidx.compose.foundation:foundation-layout-android:1.11.4
androidx.compose.foundation:foundation-layout:1.11.4
androidx.compose.foundation:foundation:1.11.4
androidx.compose.material3.adaptive:adaptive-android:1.2.0
androidx.compose.material3.adaptive:adaptive-layout-android:1.2.0
androidx.compose.material3.adaptive:adaptive-layout:1.2.0
androidx.compose.material3.adaptive:adaptive-navigation-android:1.2.0
androidx.compose.material3.adaptive:adaptive-navigation:1.2.0
androidx.compose.material3.adaptive:adaptive:1.2.0
androidx.compose.material3:material3-adaptive-navigation-suite-android:1.4.0
androidx.compose.material3:material3-adaptive-navigation-suite:1.4.0
androidx.compose.material3:material3-android:1.4.0
androidx.compose.material3:material3-window-size-class-android:1.4.0
androidx.compose.material3:material3-window-size-class:1.4.0
androidx.compose.material3:material3:1.4.0
androidx.compose.material:material-icons-core-android:1.7.8
androidx.compose.material:material-icons-core:1.7.8
androidx.compose.material:material-icons-extended-android:1.7.8
androidx.compose.material:material-icons-extended:1.7.8
androidx.compose.material:material-ripple-android:1.11.4
androidx.compose.material:material-ripple:1.11.4
androidx.compose.runtime:runtime-android:1.11.4
androidx.compose.runtime:runtime-annotation-android:1.11.4
androidx.compose.runtime:runtime-annotation:1.11.4
androidx.compose.runtime:runtime-retain-android:1.11.4
androidx.compose.runtime:runtime-retain:1.11.4
androidx.compose.runtime:runtime-saveable-android:1.11.4
androidx.compose.runtime:runtime-saveable:1.11.4
androidx.compose.runtime:runtime:1.11.4
androidx.compose.ui:ui-android:1.11.4
androidx.compose.ui:ui-geometry-android:1.11.4
androidx.compose.ui:ui-geometry:1.11.4
androidx.compose.ui:ui-graphics-android:1.11.4
androidx.compose.ui:ui-graphics:1.11.4
androidx.compose.ui:ui-text-android:1.11.4
androidx.compose.ui:ui-text:1.11.4
androidx.compose.ui:ui-tooling-preview-android:1.11.4
androidx.compose.ui:ui-tooling-preview:1.11.4
androidx.compose.ui:ui-unit-android:1.11.4
androidx.compose.ui:ui-unit:1.11.4
androidx.compose.ui:ui-util-android:1.11.4
androidx.compose.ui:ui-util:1.11.4
androidx.compose.ui:ui:1.11.4
androidx.compose:compose-bom:2026.06.01
androidx.concurrent:concurrent-futures-ktx:1.1.0
androidx.concurrent:concurrent-futures:1.1.0
androidx.core:core-backported-fixes:1.0.0
androidx.core:core-ktx:1.18.0
androidx.core:core-splashscreen:1.2.0
androidx.core:core-viewtree:1.0.0
androidx.core:core:1.18.0
androidx.cursoradapter:cursoradapter:1.0.0
androidx.customview:customview-poolingcontainer:1.0.0
androidx.customview:customview:1.0.0
androidx.datastore:datastore-android:1.3.0
androidx.datastore:datastore-core-android:1.3.0
androidx.datastore:datastore-core-okio-jvm:1.3.0
androidx.datastore:datastore-core-okio:1.3.0
androidx.datastore:datastore-core:1.3.0
androidx.datastore:datastore-preferences-android:1.3.0
androidx.datastore:datastore-preferences-core-android:1.3.0
androidx.datastore:datastore-preferences-core:1.3.0
androidx.datastore:datastore-preferences-external-protobuf:1.3.0
androidx.datastore:datastore-preferences-proto:1.3.0
androidx.datastore:datastore-preferences:1.3.0
androidx.datastore:datastore:1.3.0
androidx.documentfile:documentfile:1.1.0
androidx.drawerlayout:drawerlayout:1.0.0
androidx.dynamicanimation:dynamicanimation:1.0.0
androidx.emoji2:emoji2-views-helper:1.4.0
androidx.emoji2:emoji2:1.4.0
androidx.exifinterface:exifinterface:1.4.2
androidx.fragment:fragment:1.5.4
androidx.graphics:graphics-path:1.0.1
androidx.interpolator:interpolator:1.0.0
androidx.legacy:legacy-support-core-utils:1.0.0
androidx.lifecycle:lifecycle-common-java8:2.10.0
androidx.lifecycle:lifecycle-common-jvm:2.10.0
androidx.lifecycle:lifecycle-common:2.10.0
androidx.lifecycle:lifecycle-livedata-core-ktx:2.10.0
androidx.lifecycle:lifecycle-livedata-core:2.10.0
androidx.lifecycle:lifecycle-livedata:2.10.0
androidx.lifecycle:lifecycle-process:2.10.0
androidx.lifecycle:lifecycle-runtime-android:2.10.0
androidx.lifecycle:lifecycle-runtime-compose-android:2.10.0
androidx.lifecycle:lifecycle-runtime-compose:2.10.0
androidx.lifecycle:lifecycle-runtime-ktx-android:2.10.0
androidx.lifecycle:lifecycle-runtime-ktx:2.10.0
androidx.lifecycle:lifecycle-runtime:2.10.0
androidx.lifecycle:lifecycle-service:2.10.0
androidx.lifecycle:lifecycle-viewmodel-android:2.10.0
androidx.lifecycle:lifecycle-viewmodel-compose-android:2.10.0
androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0
androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0
androidx.lifecycle:lifecycle-viewmodel-savedstate-android:2.10.0
androidx.lifecycle:lifecycle-viewmodel-savedstate:2.10.0
androidx.lifecycle:lifecycle-viewmodel:2.10.0
androidx.loader:loader:1.0.0
androidx.localbroadcastmanager:localbroadcastmanager:1.0.0
androidx.media3:media3-common:1.11.1
androidx.media3:media3-container:1.11.1
androidx.media3:media3-database:1.11.1
androidx.media3:media3-datasource-okhttp:1.11.1
androidx.media3:media3-datasource:1.11.1
androidx.media3:media3-decoder:1.11.1
androidx.media3:media3-exoplayer:1.11.1
androidx.media3:media3-extractor:1.11.1
androidx.media3:media3-muxer:1.11.1
androidx.media3:media3-ui:1.11.1
androidx.navigation:navigation-common-android:2.9.8
androidx.navigation:navigation-common:2.9.8
androidx.navigation:navigation-compose-android:2.9.8
androidx.navigation:navigation-compose:2.9.8
androidx.navigation:navigation-runtime-android:2.9.8
androidx.navigation:navigation-runtime:2.9.8
androidx.navigationevent:navigationevent-android:1.0.0
androidx.navigationevent:navigationevent-compose-android:1.0.0
androidx.navigationevent:navigationevent-compose:1.0.0
androidx.navigationevent:navigationevent:1.0.0
androidx.print:print:1.0.0
androidx.profileinstaller:profileinstaller:1.4.1
androidx.recyclerview:recyclerview:1.3.0
androidx.resourceinspection:resourceinspection-annotation:1.0.1
androidx.room:room-common-jvm:2.7.0
androidx.room:room-common:2.7.0
androidx.room:room-runtime-android:2.7.0
androidx.room:room-runtime:2.7.0
androidx.savedstate:savedstate-android:1.4.0
androidx.savedstate:savedstate-compose-android:1.4.0
androidx.savedstate:savedstate-compose:1.4.0
androidx.savedstate:savedstate-ktx:1.4.0
androidx.savedstate:savedstate:1.4.0
androidx.sqlite:sqlite-android:2.5.0
androidx.sqlite:sqlite-framework-android:2.5.0
androidx.sqlite:sqlite-framework:2.5.0
androidx.sqlite:sqlite:2.5.0
androidx.startup:startup-runtime:1.2.0
androidx.tracing:tracing-android:2.0.1
androidx.tracing:tracing-ktx:2.0.1
androidx.tracing:tracing:2.0.1
androidx.transition:transition:1.6.0
androidx.vectordrawable:vectordrawable-animated:1.1.0
androidx.vectordrawable:vectordrawable:1.1.0
androidx.versionedparcelable:versionedparcelable:1.1.1
androidx.viewpager:viewpager:1.0.0
androidx.webkit:webkit:1.18.0
androidx.window:window-core-android:1.5.0
androidx.window:window-core:1.5.0
androidx.window:window:1.5.0
androidx.work:work-runtime-ktx:2.12.0
androidx.work:work-runtime:2.12.0
com.google.accompanist:accompanist-drawablepainter:0.37.3
com.google.auto.value:auto-value-annotations:1.6.3
com.google.code.findbugs:jsr305:3.0.2
com.google.dagger:dagger:2.59
com.google.errorprone:error_prone_annotations:2.28.0
com.google.guava:failureaccess:1.0.2
com.google.guava:guava:33.3.1-android
com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava
com.google.j2objc:j2objc-annotations:3.0.0
com.google.zxing:core:3.5.4
com.squareup.okhttp3:okhttp-android:5.4.0
com.squareup.okhttp3:okhttp-sse:5.4.0
com.squareup.okhttp3:okhttp:5.4.0
com.squareup.okio:okio-jvm:3.17.0
com.squareup.okio:okio:3.17.0
io.coil-kt.coil3:coil-android:3.5.0
io.coil-kt.coil3:coil-compose-android:3.5.0
io.coil-kt.coil3:coil-compose-core-android:3.5.0
io.coil-kt.coil3:coil-compose-core:3.5.0
io.coil-kt.coil3:coil-compose:3.5.0
io.coil-kt.coil3:coil-core-android:3.5.0
io.coil-kt.coil3:coil-core:3.5.0
io.coil-kt.coil3:coil-network-core-android:3.5.0
io.coil-kt.coil3:coil-network-core:3.5.0
io.coil-kt.coil3:coil-network-okhttp-android:3.5.0
io.coil-kt.coil3:coil-network-okhttp:3.5.0
io.coil-kt.coil3:coil-video:3.5.0
io.coil-kt.coil3:coil:3.5.0
jakarta.inject:jakarta.inject-api:2.0.1
javax.inject:javax.inject:1
org.checkerframework:checker-qual:3.43.0
org.jetbrains.androidx.lifecycle:lifecycle-common:2.9.6
org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6
org.jetbrains.androidx.lifecycle:lifecycle-runtime:2.9.6
org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-savedstate:2.9.6
org.jetbrains.androidx.lifecycle:lifecycle-viewmodel:2.9.6
org.jetbrains.androidx.savedstate:savedstate-compose:1.3.6
org.jetbrains.androidx.savedstate:savedstate:1.3.6
org.jetbrains.compose.animation:animation-core:1.11.1
org.jetbrains.compose.animation:animation:1.11.1
org.jetbrains.compose.foundation:foundation-layout:1.11.1
org.jetbrains.compose.foundation:foundation:1.11.1
org.jetbrains.compose.runtime:runtime-saveable:1.11.1
org.jetbrains.compose.runtime:runtime:1.11.1
org.jetbrains.compose.ui:ui-geometry:1.11.1
org.jetbrains.compose.ui:ui-graphics:1.11.1
org.jetbrains.compose.ui:ui-text:1.11.1
org.jetbrains.compose.ui:ui-unit:1.11.1
org.jetbrains.compose.ui:ui-util:1.11.1
org.jetbrains.compose.ui:ui:1.11.1
org.jetbrains.kotlin:kotlin-stdlib-common:2.4.21
org.jetbrains.kotlin:kotlin-stdlib:2.4.21
org.jetbrains.kotlinx:atomicfu-jvm:0.28.0
org.jetbrains.kotlinx:atomicfu:0.28.0
org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0
org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.11.0
org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0
org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0
org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.11.0
org.jetbrains.kotlinx:kotlinx-serialization-bom:1.13.0
org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.13.0
org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0
org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.13.0
org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0
org.jetbrains:annotations:23.0.0
org.jspecify:jspecify:1.0.0
"""
