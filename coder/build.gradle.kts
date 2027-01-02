import java.util.Properties
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing is optional: without keystore.properties (fresh clone, CI, F-Droid's build
// server) assembleRelease still runs and produces an unsigned APK.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use(::load)
}

android {
    namespace = "com.opdcode"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.opdcode"
        minSdk = 29
        targetSdk = 36
        versionCode = 15
        versionName = "0.6.7"
        // A version the app made of itself, see docs/OWN_CODE.md. The code stays, so that the next release goes on top.
        providers.gradleProperty("ownBuild").orNull?.let { versionName += "+own.$it" }
    }

    signingConfigs {
        if (keystoreProperties.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // Code shrinking only: F-Droid advises against the resource shrinker for reproducible builds.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            // AGP would embed the checkout's HEAD in META-INF/version-control-info.textproto, which
            // can never match the tag the APK is published from: the release is built before that
            // commit exists.
            vcsInfo { include = false }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The app's own strings are English-only. Dropping the dependency-provided translations keeps
    // aapt2 from packing 84 locale configs of Material3/Media3/AppCompat strings into
    // resources.arsc, without the non-determinism of the resource shrinker.
    androidResources {
        localeFilters.add("en")
    }

    sourceSets.getByName("test").kotlin.srcDir("../core/connect/src/testShared/kotlin")

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric tests read the app manifest, the theme and the string resources.
        unitTests.isIncludeAndroidResources = true
    }

    dependenciesInfo {
        // Read only by Google; F-Droid rejects APKs that carry the dependency-metadata block.
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        jniLibs {
            // GitHub's command line tool is a program, and Android only starts one that lies on the phone as a file.
            useLegacyPackaging = true
            // It has no symbols to strip, and untouched it stays the file that tools/gh/build.sh made.
            keepDebugSymbols.add("**/libgh.so")
        }
        resources {
            // Coroutine debug probes are only read by kotlinx-coroutines-debug, which is not packaged.
            excludes.add("/DebugProbesKt.bin")
            // AndroidX version stamps are build metadata; nothing in the APK reads them at runtime.
            excludes.add("/META-INF/*.version")
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkDependencies = false
    }
}

// LicensesTest checks the licence list against the coordinates :coder really resolves, so the debug
// variant's runtime classpath is written next to the other build outputs and the path is handed to
// the test JVM. Only published modules are kept: project modules are this repository's own code,
// and the filter runs before their variants would have to be selected.
val licenceClasspathFile = layout.buildDirectory.file("licences/debug-runtime-classpath.txt")

abstract class GenerateLicenceClasspath : DefaultTask() {
    @get:Input
    abstract val coordinates: ListProperty<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun write() {
        val file = output.get().asFile
        file.parentFile.mkdirs()
        file.writeText(coordinates.get().joinToString(separator = "\n", postfix = "\n"))
    }
}

val generateLicenceClasspath = tasks.register<GenerateLicenceClasspath>("generateLicenceClasspath") {
    description = "Writes the resolved `:coder` debug runtime classpath coordinates for LicensesTest."
    output.set(licenceClasspathFile)
}

androidComponents {
    onVariants { variant ->
        if (variant.name != "debug") return@onVariants
        val runtimeClasspath = variant.runtimeConfiguration
        val coordinates = provider {
            runtimeClasspath.incoming
                .artifactView { componentFilter { it is ModuleComponentIdentifier } }
                .artifacts
                .artifacts
                .map { it.id.componentIdentifier }
                .filterIsInstance<ModuleComponentIdentifier>()
                .map { "${it.group}:${it.module}:${it.version}" }
                .distinct()
                .sorted()
        }
        generateLicenceClasspath.configure {
            this.coordinates.set(coordinates)
        }
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(generateLicenceClasspath)
    systemProperty("opdcode.licences.runtimeClasspath", licenceClasspathFile.get().asFile.absolutePath)
    // LicensesTest reads the repository NOTICE, so an edit to it must not leave a stale test task.
    inputs.file(rootProject.file("NOTICE"))
    inputs.file(rootProject.file("tools/gh/build.sh"))
    inputs.file(rootProject.file("tools/tinyasr/build.sh"))
    // File names outside ASCII only exist on a JVM whose locale can write them, as Android's always can.
    environment("LC_ALL", "C.UTF-8")
}

dependencies {
    // Theme, type and shared components. It brings :core:model along; nothing here uses that.
    implementation(project(":core:designsystem"))
    // GitHub and Google Drive.
    implementation(project(":core:connect"))
    // The microphone in the prompts.
    implementation(project(":core:voice"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // Signs a new version of this app on the phone.
    implementation(libs.apksig)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    debugImplementation(libs.compose.ui.test.manifest)
}
