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
    namespace = "com.opdapk"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.opdapk"
        minSdk = 29
        targetSdk = 36
        versionCode = 15
        versionName = "0.5.1"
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
            // A pretend Open Design Cloud for the emulator (tools/mock-cloud.py). Debug builds only.
            val cloudUrl = providers.gradleProperty("opdCloudUrl").orNull.orEmpty()
            require(cloudUrl.isEmpty() || Regex("http://(127\\.0\\.0\\.1|localhost)(:\\d+)?").matches(cloudUrl)) {
                "opdCloudUrl must be a loopback address such as http://127.0.0.1:8899"
            }
            buildConfigField("String", "CLOUD_URL", "\"$cloudUrl\"")
        }
        release {
            // Code shrinking only: F-Droid advises against the resource shrinker for reproducible builds.
            isMinifyEnabled = true
            // Never read from a property, so no release build can be pointed away from the service.
            buildConfigField("String", "CLOUD_URL", "\"\"")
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

    // AGP's JavaResCompressionTransform filters META-INF/LICENSE.txt out of every dependency with
    // its built-in default excludes, and its parameters are fixed before this project's packaging
    // options exist, so checker-qual's MIT text cannot arrive from its jar. The app contributes the
    // same bytes itself, as a java resource; the file lives beside the other bundled licence texts.
    sourceSets.getByName("main").resources.srcDir("src/main/assets/licenses/java-resources")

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
            // GitHub's gh is a program that the app starts, and Android runs only files it has unpacked itself.
            useLegacyPackaging = true
            // It comes without debug symbols already; touching it would change the checked file.
            keepDebugSymbols.add("**/libgh.so")
        }
        resources {
            // License and notice files travel with the binary: MIT requires its notice and
            // Apache-2.0 §4(d) keeps the NOTICE. AGP seeds this set with its default excludes,
            // META-INF/LICENSE.txt among them; removing the path is the only supported way to keep
            // it, because AGP's java-resource transform has already dropped every jar-provided copy
            // and only the app's own java resource is left to package.
            excludes.remove("/META-INF/LICENSE.txt")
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

// LicensesTest checks the licence list against the coordinates :app really resolves, so the debug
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
    description = "Writes the resolved :app debug runtime classpath coordinates for LicensesTest."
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
    systemProperty("opdapk.licences.runtimeClasspath", licenceClasspathFile.get().asFile.absolutePath)
    // NoticeTest reads the repository NOTICE, so an edit to it must not leave a stale test task.
    inputs.file(rootProject.file("NOTICE"))
    inputs.file(rootProject.file("tools/gh/build.sh"))
    inputs.file(rootProject.file("tools/tinyasr/build.sh"))
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:connect"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:voice"))
    implementation(project(":feature:studio"))
    implementation(project(":feature:design"))
    implementation(project(":feature:pipeline"))
    implementation(project(":feature:library"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.navigation.suite)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.video)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.datasource.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    // ContentScrollTest drives real lists through the shell's scroll host.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    debugImplementation(libs.compose.ui.test.manifest)
}
