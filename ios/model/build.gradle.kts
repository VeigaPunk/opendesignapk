plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// The shapes of OPD Studio's data.
val model = tasks.register<Exec>("port-model") {
    val out = layout.buildDirectory.dir("ported/model").get()
    inputs.dir(rootProject.file("../core/model/src/main/kotlin"))
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), "model", out.asFile)
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64(), linuxX64()).forEach { it.compilations["main"].defaultSourceSet.kotlin.srcDir(model) }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        api(project(":compat"))
        api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    }
}
