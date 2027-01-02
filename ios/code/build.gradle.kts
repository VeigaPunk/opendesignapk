plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

// OPD Code's screens and what runs behind them, and the framework that the Xcode project takes in.
val source = tasks.register<Exec>("port-code") {
    val out = layout.buildDirectory.dir("ported/code").get()
    inputs.dir(rootProject.file("../coder/src/main/kotlin"))
    inputs.dir("overrides")
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), "code", out.asFile)
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilations["main"].defaultSourceSet.kotlin.srcDir(source)
        target.binaries.framework {
            baseName = "OpdCode"
            isStatic = false
            binaryOption("bundleId", "com.opdcode.kit")
            freeCompilerArgs += listOf("-Xoverride-konan-properties=osVersionMin.ios_arm64=16.0;osVersionMin.ios_simulator_arm64=16.0")
        }
    }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        implementation(project(":code-core"))
        implementation(project(":design"))
        implementation(project(":connect"))
    }
}
