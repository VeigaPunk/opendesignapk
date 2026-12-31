plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// The part of OPD Studio without a screen: the gateway, the cloud accounts, jobs and pairing.
fun port(name: String, vararg from: String) = tasks.register<Exec>("port-$name") {
    val out = layout.buildDirectory.dir("ported/$name").get()
    from.forEach { inputs.dir(rootProject.file("../$it")) }
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), name, out.asFile)
}
val network = port("network", "core/network/src/main/kotlin")
val data = port("data", "core/data/src/main/kotlin")
val tests = listOf(
    port("model-test", "core/model/src/test/kotlin"), port("network-test", "core/network/src/test/kotlin"), port("data-test", "core/data/src/test/kotlin"),
    port("connect-shared-test", "core/connect/src/testShared/kotlin"),
)

kotlin {
    val linux = linuxX64()
    listOf(iosArm64(), iosSimulatorArm64(), linux).forEach { target ->
        target.compilations["main"].defaultSourceSet.kotlin.srcDirs(network, data)
        target.compilations["test"].defaultSourceSet.kotlin.srcDirs(tests, "test", "../testing/shared", if (target == linux) "../testing/linux" else "../testing/ios")
    }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        api(project(":model"))
        api(project(":connect-core"))
        api("androidx.datastore:datastore-preferences-core:1.2.1")
    }
    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    environment("OPD_REPOSITORY", rootProject.file("..").absolutePath)
    environment("SIMCTL_CHILD_OPD_REPOSITORY", rootProject.file("..").absolutePath)
}
