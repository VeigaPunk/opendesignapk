plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// Other services without a screen: sign-in, GitHub, Google Drive and the platforms to publish on.
fun port(name: String, vararg from: String) = tasks.register<Exec>("port-$name") {
    val out = layout.buildDirectory.dir("ported/$name").get()
    from.forEach { inputs.dir(rootProject.file("../$it")) }
    inputs.dir("overrides")
    inputs.file(rootProject.file("tools/port.py"))
    outputs.dir(out)
    commandLine("python3", rootProject.file("tools/port.py"), name, out.asFile)
}
val connect = port("connect-core", "core/connect/src/main/kotlin")
val tests = listOf(port("connect-test", "core/connect/src/test/kotlin"), port("connect-shared-test", "core/connect/src/testShared/kotlin"))

kotlin {
    val linux = linuxX64()
    listOf(iosArm64(), iosSimulatorArm64(), linux).forEach { target ->
        target.compilations["main"].defaultSourceSet.kotlin.srcDir(connect)
        target.compilations["test"].defaultSourceSet.kotlin.srcDirs(tests, "../testing/shared", if (target == linux) "../testing/linux" else "../testing/ios")
    }
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime") }
    sourceSets.commonMain.dependencies {
        api(project(":model"))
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
