plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

// Colours, type and parts that both apps are built with, and the shapes of OPD Studio's data.
fun port(name: String, from: String) = tasks.register<Exec>("port-$name") {
    val out = layout.buildDirectory.dir("ported/$name").get()
    inputs.dir(rootProject.file("../$from"))
    inputs.dir("overrides")
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), name, out.asFile)
}
val model = port("model", "core/model/src/main/kotlin")
val design = port("design", "core/designsystem/src/main/kotlin")

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { it.compilations["main"].defaultSourceSet.kotlin.srcDirs(model, design) }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        api(project(":phone"))
        api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    }
}
