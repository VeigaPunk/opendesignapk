plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.opdapk.core.data"
    buildFeatures {
        buildConfig = false
    }
    sourceSets.getByName("test").kotlin.srcDir("../connect/src/testShared/kotlin")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:network"))
    api(project(":core:connect"))
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
}
