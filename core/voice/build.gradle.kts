plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.opdapk.core.voice"
    buildFeatures {
        compose = true
        buildConfig = false
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    // tools/tinyasr/build.sh puts the speech recognition here: the phones' build into every APK, the
    // emulator's only into debug ones.
    sourceSets.getByName("main").jniLibs.srcDir("native/release")
    sourceSets.getByName("debug").jniLibs.srcDir("native/debug")
}

// A debug build works without it and shows no microphone. A release must not lose it by accident.
val checkVoice = tasks.register("checkVoice") {
    description = "Fails when a release would go out without speech recognition."
    val library = layout.projectDirectory.file("native/release/arm64-v8a/libopdvoice.so").asFile
    val wanted = providers.gradleProperty("opd.voice").orNull != "off"
    doLast {
        if (wanted && !library.isFile) throw GradleException("The speech recognition is missing. Run tools/tinyasr/build.sh, or build with -Popd.voice=off to leave it out.")
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkVoice) }

tasks.withType<Test>().configureEach {
    // LiveVoiceCheck runs only when it is given a folder with languages and recordings.
    systemProperty("java.library.path", layout.projectDirectory.dir("native/host").asFile.absolutePath)
    providers.environmentVariable("OPD_VOICE_LIVE").orNull?.let { systemProperty("opd.voice.live", it) }
}

dependencies {
    implementation(project(":core:designsystem"))
    api(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
}
