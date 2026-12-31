plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

// The screens for other services, which both apps use.
val source = tasks.register<Exec>("port-connect") {
    val out = layout.buildDirectory.dir("ported/connect").get()
    inputs.dir(rootProject.file("../core/connect/src/main/kotlin"))
    inputs.dir("overrides")
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), "connect", out.asFile)
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { it.compilations["main"].defaultSourceSet.kotlin.srcDir(source) }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        api(project(":connect-core"))
        implementation(project(":design"))
    }
}
