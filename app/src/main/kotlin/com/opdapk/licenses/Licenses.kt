package com.opdapk.licenses

/**
 * Every open-source component the APK ships, with the licence it is distributed under. Rendered by
 * the licences screen; links are the project home pages so the full text is one tap away.
 */
data class LicenseEntry(
    val name: String,
    val version: String,
    val license: String,
    val url: String,
)

object Licenses {
    val entries: List<LicenseEntry> = listOf(
        LicenseEntry("Kotlin standard library", "2.4.21", "Apache-2.0", "https://kotlinlang.org"),
        LicenseEntry("AndroidX Core", "1.18.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        LicenseEntry("AndroidX Activity", "1.13.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/activity"),
        LicenseEntry("AndroidX Lifecycle", "2.10.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/lifecycle"),
        LicenseEntry("AndroidX Navigation", "2.9.8", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/navigation"),
        LicenseEntry("Compose UI / Foundation / Material 3", "2026.06.01", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose"),
        LicenseEntry("Material 3 adaptive navigation suite", "1.4.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/compose-material3"),
        LicenseEntry("AndroidX DataStore", "1.3.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/datastore"),
        LicenseEntry("AndroidX WebKit", "1.18.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/webkit"),
        LicenseEntry("AndroidX WorkManager", "2.12.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/work"),
        LicenseEntry("AndroidX CameraX", "1.7.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/camera"),
        LicenseEntry("AndroidX SplashScreen", "1.2.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
        LicenseEntry("AndroidX ExifInterface", "1.4.2", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/exifinterface"),
        LicenseEntry("AndroidX DocumentFile", "1.1.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/documentfile"),
        LicenseEntry("AndroidX Palette", "1.0.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/palette"),
        LicenseEntry("Media3 ExoPlayer, UI and HTTP data source", "1.11.1", "Apache-2.0", "https://developer.android.com/media/media3"),
        LicenseEntry("Coil (image loading)", "3.5.0", "Apache-2.0", "https://coil-kt.github.io/coil/"),
        LicenseEntry("OkHttp and OkHttp SSE", "5.4.0", "Apache-2.0", "https://square.github.io/okhttp/"),
        LicenseEntry("kotlinx.coroutines", "1.11.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines"),
        LicenseEntry("kotlinx.serialization", "1.13.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization"),
        LicenseEntry("kotlinx.collections.immutable", "0.5.2", "Apache-2.0", "https://github.com/Kotlin/kotlinx.collections.immutable"),
        LicenseEntry("ZXing core (QR decoding)", "3.5.4", "Apache-2.0", "https://github.com/zxing/zxing"),
        LicenseEntry(
            name = "Protocol Buffers runtime (bundled by DataStore for its metadata)",
            version = "protobuf-javalite",
            license = "BSD-3-Clause",
            url = "https://github.com/protocolbuffers/protobuf",
        ),
    )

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
