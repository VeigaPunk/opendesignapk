import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// App registrations that come with a build, so that people need none of their own. A fresh clone has
// none, and connect.properties is ignored by git. TikTok's secret must never be in an app, so there
// is no place for it here.
val registrations = Properties().apply {
    val file = rootProject.file("connect.properties")
    if (file.isFile) file.inputStream().use(::load)
}

android {
    namespace = "com.opdapk.core.connect"
    buildFeatures {
        compose = true
        buildConfig = true
    }
    defaultConfig {
        for ((field, key) in listOf("GOOGLE_ID" to "google.id", "GOOGLE_SECRET" to "google.secret", "X_ID" to "x.id")) {
            val value = registrations.getProperty(key).orEmpty().trim()
            require(Regex("[A-Za-z0-9._-]*").matches(value)) { "$key in connect.properties contains characters that do not belong there" }
            buildConfigField("String", field, "\"$value\"")
        }
    }
    // tools/gh/build.sh puts GitHub's command line tool here: the phones' build into every APK, the
    // emulator's only into debug ones, and its licences next to it.
    sourceSets.getByName("main").jniLibs.srcDir("gh/release")
    sourceSets.getByName("main").assets.srcDir("gh/assets")
    sourceSets.getByName("debug").jniLibs.srcDir("gh/debug")
    // The pretended services, which the tests of the apps use too.
    sourceSets.getByName("test").kotlin.srcDir("src/testShared/kotlin")
}

// A debug build works without the tool, and says in the app that it is missing. A release must not
// lose it by accident.
val checkGh = tasks.register("checkGh") {
    description = "Fails when a release would go out without GitHub's command line tool."
    val tool = layout.projectDirectory.file("gh/release/arm64-v8a/libgh.so").asFile
    val wanted = providers.gradleProperty("opd.gh").orNull != "off"
    doLast {
        if (wanted && !tool.isFile) throw GradleException("GitHub's command line tool is missing. Run tools/gh/build.sh, or build with -Popd.gh=off to leave it out.")
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkGh) }

dependencies {
    api(project(":core:model"))
    api(libs.okhttp)
    implementation(project(":core:designsystem"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
