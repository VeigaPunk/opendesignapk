plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.opdapk.core.network"
    buildFeatures {
        buildConfig = false
    }
    // The published catalogue the cloud tests read, kept once with the other captures.
    sourceSets["test"].resources.directories.add(rootProject.file("research/cloud-fixtures").path)
}

dependencies {
    api(project(":core:model"))
    api(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.turbine)
}
