import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Signing: keystore.properties in the project root (not in version control) with
//   storeFile=..., storePassword=..., keyAlias=..., keyPassword=...
// Without it the release build is signed with the debug key so that it can still be installed.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

android {
    namespace = "io.github.madtreasures.slicy"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.madtreasures.slicy"
        minSdk = 28
        targetSdk = 36
        versionCode = 10
        versionName = "2.3.2"
        ndk {
            // the slicing engine is built for 64 bit ARM, which is what current phones are
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (keystoreProperties.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // No code shrinking: the app is open source anyway, and the native engine finds its
            // Kotlin classes by name.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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

    packaging {
        resources {
            excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
        }
    }

    lint {
        // German and English are complete; the engine brings its own translations
        disable += "MissingTranslation"
        // The slicing engine is built for phones (64 bit ARM) only, see defaultConfig.ndk
        disable += "ChromeOsAbiSupport"
        // The versions in gradle/libs.versions.toml are the ones the app was built and tested with;
        // that newer ones exist is worth knowing, but nothing to act on with every build.
        informational += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        checkReleaseBuilds = true
        abortOnError = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // JourneyTest drives the whole app on this PC. It needs the engine built for the PC:
                //   -PslicyHostLib=<directory with libslicy.so>   (native/.work/build/host)
                // and optionally
                //   -PslicyLan=<it.properties>   the stand-in for a printer (scripts/lan-testserver.sh)
                //   -PslicyShots=<directory>     where to put pictures of the screens
                //   -PslicySamples=<directory>   recorded status files for the printer families
                //   -PslicySampleProject=<file>  a project file of Bambu Studio (.3mf) to open, e.g. one of
                //                                resources/calib/filament_flow in the sources of Bambu Studio
                //   -PslicyStepSamples=<dir>     the STEP models in native/tests/data/step
                val hostLib = providers.gradleProperty("slicyHostLib").orNull
                val lan = providers.gradleProperty("slicyLan").orNull
                val shots = providers.gradleProperty("slicyShots").orNull
                providers.gradleProperty("slicyStepSamples").orNull?.let { directory ->
                    val samples = rootProject.file(directory)
                    test.systemProperty("slicy.stepSamples", samples.absolutePath)
                    test.inputs.dir(samples).withPropertyName("stepSamples")
                }
                providers.gradleProperty("slicySamples").orNull?.let { directory ->
                    test.systemProperty("slicy.samples", directory)
                    test.inputs.dir(directory).withPropertyName("printerStatusSamples")
                }
                val sampleProject = providers.gradleProperty("slicySampleProject").orNull
                if (hostLib != null) {
                    test.systemProperty("java.library.path", hostLib)
                    test.systemProperty("slicy.hostLib", hostLib)
                    test.inputs.dir(hostLib)
                }
                if (lan != null) {
                    test.systemProperty("slicy.lan", lan)
                    // what the stand-in printer answers is not an input Gradle knows about
                    test.outputs.upToDateWhen { false }
                    test.outputs.cacheIf { false }
                }
                if (sampleProject != null) test.systemProperty("slicy.sampleProject", sampleProject)
                if (shots != null) test.systemProperty("slicy.shots", shots)
                test.inputs.property("slicyLan", lan ?: "")
                test.inputs.property("slicyShots", shots ?: "")
                // Android names files in UTF-8, whatever the language of the PC is
                test.environment("LC_ALL", "C.UTF-8")
                // only concerns the TLS implementation of the JDK, see printerlink/build.gradle.kts
                test.systemProperty("jdk.tls.client.enableSessionTicketExtension", "false")
                // draw for real, so that the pictures show what a phone would show
                test.systemProperty("robolectric.graphicsMode", "NATIVE")
                // one engine per process: every test class gets its own JVM
                test.forkEvery = 1
                test.maxHeapSize = "3g"
                test.testLogging {
                    events("failed", "skipped")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    // the recorded status report of an H2D, which the stand-in printer of JourneyTest sends
    sourceSets["test"].resources.srcDir(rootProject.file("printerlink/src/test/resources"))
}

/** Puts the licence texts into the app, where "About this app" shows them. */
abstract class LegalAssetsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val license: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notices: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = outputDirectory.get().asFile.resolve("legal")
        target.deleteRecursively()
        target.mkdirs()
        license.get().asFile.copyTo(target.resolve("LICENSE.txt"), overwrite = true)
        notices.get().asFile.copyTo(target.resolve("NOTICES.txt"), overwrite = true)
    }
}

androidComponents {
    onVariants { variant ->
        val task = tasks.register<LegalAssetsTask>("legalAssets${variant.name.replaceFirstChar { it.uppercase() }}") {
            license.set(rootProject.layout.projectDirectory.file("LICENSE"))
            notices.set(rootProject.layout.projectDirectory.file("THIRD_PARTY_NOTICES.md"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, LegalAssetsTask::outputDirectory)
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Reuse the engine's synthetic Bambu Studio projects in the app's import journeys.
// Compile just the fixture builder, only for local unit tests.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name.endsWith("UnitTestKotlin")) {
        source(rootProject.file("engine/src/test/kotlin/io/github/madtreasures/slicy/engine/TestProjects.kt"))
    }
}

dependencies {
    implementation(project(":engine"))
    implementation(project(":printerlink"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    // Local TLS camera servers and generated RTP clips used by the Live tests.
    testImplementation(testFixtures(project(":printerlink")))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // the 3D views are drawn on the PC with Mesa's software renderer; without it those tests are skipped
    testImplementation(libs.lwjgl)
    testImplementation(libs.lwjgl.egl)
    testImplementation(libs.lwjgl.opengles)
    testRuntimeOnly(variantOf(libs.lwjgl) { classifier("natives-linux") })
    testRuntimeOnly(variantOf(libs.lwjgl.opengles) { classifier("natives-linux") })
}
