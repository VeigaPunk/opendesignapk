plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// The part of OPD Code without a screen: providers, the agent, files and storage.
val ported = layout.buildDirectory.dir("ported")
fun port(name: String, from: String) = tasks.register<Exec>("port-$name") {
    val out = ported.get().dir(name)
    inputs.dir(rootProject.file("../$from"))
    inputs.dir("overrides")
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), name, out.asFile)
}
val main = port("code-core", "coder/src/main/kotlin")
val tests = listOf(port("code-core-test", "coder/src/test/kotlin"), port("connect-shared-test", "core/connect/src/testShared/kotlin"))

kotlin {
    val phone = listOf(iosArm64(), iosSimulatorArm64())
    val linux = linuxX64()
    (phone + linux).forEach { target ->
        target.compilations["main"].defaultSourceSet.kotlin.srcDir(main)
        target.compilations["test"].defaultSourceSet.kotlin.srcDirs(tests, "test", "../testing/shared", if (target == linux) "../testing/linux" else "../testing/ios")
    }
    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime")
    }
    sourceSets.commonMain.dependencies {
        api(project(":compat"))
        api(project(":connect-core"))
        api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    }
    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    // What the APK carries as resources and assets; a path on this machine is fine for the simulator too.
    environment("OPD_REPOSITORY", rootProject.file("..").absolutePath)
    environment("SIMCTL_CHILD_OPD_REPOSITORY", rootProject.file("..").absolutePath)
}
