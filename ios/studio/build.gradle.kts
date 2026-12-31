plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

// OPD Studio's screens and what runs behind them, and the framework that the Xcode project takes in.
fun port(name: String, vararg from: String) = tasks.register<Exec>("port-$name") {
    val out = layout.buildDirectory.dir("ported/$name").get()
    from.forEach { inputs.dir(rootProject.file("../$it")) }
    inputs.dir("overrides")
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), name, out.asFile)
}
val sources = listOf(
    port("studio", "app/src/main/kotlin"), port("studio-library", "feature/library/src/main/kotlin"), port("studio-design", "feature/design/src/main/kotlin"),
    port("studio-pipeline", "feature/pipeline/src/main/kotlin"), port("studio-studio", "feature/studio/src/main/kotlin"), port("studio-parts", "core/designsystem/src/main/kotlin"),
    port("studio-data", "core/data/src/main/kotlin"),
)

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilations["main"].defaultSourceSet.kotlin.srcDirs(sources)
        target.binaries.framework {
            baseName = "OpdStudio"
            isStatic = false
            binaryOption("bundleId", "com.opdapk.kit")
            freeCompilerArgs += listOf("-Xoverride-konan-properties=osVersionMin.ios_arm64=16.0;osVersionMin.ios_simulator_arm64=16.0")
        }
    }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        implementation(project(":studio-core"))
        implementation(project(":design"))
        implementation(project(":connect"))
        implementation("org.jetbrains.androidx.navigation:navigation-compose:2.10.0")
        implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
        implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
        implementation("org.jetbrains.compose.material3:material3-adaptive-navigation-suite:1.13.0")
        implementation("org.jetbrains.compose.material3.adaptive:adaptive:1.3.0")
        implementation("io.coil-kt.coil3:coil-compose:3.5.0")
        implementation("io.coil-kt.coil3:coil-network-core:3.5.0")
    }
}
