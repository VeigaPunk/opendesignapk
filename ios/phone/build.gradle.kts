plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
}

// What the apps use of Android itself (pictures, pickers, WebView, notices), made of the iPhone's own parts.
kotlin {
    val phone = listOf(iosArm64(), iosSimulatorArm64())
    phone.forEach { it.compilations["main"].defaultSourceSet.kotlin.srcDir("src") }
    compilerOptions {
        freeCompilerArgs.addAll("-Xsuppress-warning=PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    }
    sourceSets.commonMain.dependencies {
        api(project(":compat"))
        api("org.jetbrains.compose.ui:ui:1.13.0")
        api("org.jetbrains.compose.ui:ui-backhandler:1.13.0")
        api("org.jetbrains.compose.foundation:foundation:1.13.0")
        api("org.jetbrains.compose.animation:animation:1.13.0")
        api("org.jetbrains.compose.material3:material3:1.13.0")
        api("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    }
}
