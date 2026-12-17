// Kotlin side of the slicing engine: the JNI entry points of libslicy.so, typed models of the
// JSON that crosses the boundary and the thread that all engine calls run on.
// Plain Kotlin/JVM without Android dependencies, so that it can be tested on a PC against the
// engine built by native/scripts/build-host.sh.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    // The tests need the engine built for this PC and its resources:
    //   -PslicyHostLib=<directory with libslicy.so>   (native/.work/build/host)
    //   -PslicyResources=<resource directory>         (native/.work/resources)
    //   -PslicyModels=<directory with test models>    (optional, enables the tests that need files)
    //   -PslicyCli=<slicy_cli of the same build>       (optional; default: slicy_cli next to libslicy.so)
    //   -PslicyStepSamples=<directory with STEP tests> (default: native/tests/data/step)
    //   -PslicyArmCli=<static arm64 slicy_cli>         (also run the STEP fixtures under QEMU)
    //   -PslicyQemu=<path or command>                  (default: qemu-aarch64-static)
    val hostLib = providers.gradleProperty("slicyHostLib").orNull
    val resources = providers.gradleProperty("slicyResources").orNull
    val models = providers.gradleProperty("slicyModels").orNull
    val cli = providers.gradleProperty("slicyCli").orNull
    val stepSamples = rootProject.file(providers.gradleProperty("slicyStepSamples").getOrElse("native/tests/data/step"))
    val armCli = providers.gradleProperty("slicyArmCli").orNull
    if (hostLib != null) {
        systemProperty("java.library.path", hostLib)
        systemProperty("slicy.hostLib", hostLib)
    }
    if (resources != null) systemProperty("slicy.resources", resources)
    if (models != null) systemProperty("slicy.models", models)
    if (cli != null) systemProperty("slicy.cli", cli)
    systemProperty("slicy.stepSamples", stepSamples)
    // The child JVM that reads damaged STEP files needs the test runtime, not the Gradle worker's launcher.
    systemProperty("slicy.testClasspath", classpath.asPath)
    inputs.dir(stepSamples).withPropertyName("slicyStepSamples")
    if (armCli != null) {
        val executable = rootProject.file(armCli)
        systemProperty("slicy.armCli", executable)
        systemProperty("slicy.qemu", providers.gradleProperty("slicyQemu").getOrElse("qemu-aarch64-static"))
        inputs.file(executable).withPropertyName("slicyArmCliFile")
    }
    inputs.property("slicyHostLib", hostLib ?: "")
    inputs.property("slicyResources", resources ?: "")
    inputs.property("slicyModels", models ?: "")
    inputs.property("slicyCli", cli ?: "")
    // the content counts, not only the paths: a rebuilt engine, tool, resource or model reruns the tests
    if (hostLib != null) inputs.dir(hostLib)
    if (cli != null) inputs.file(cli).withPropertyName("slicyCliFile")
    if (resources != null) inputs.dir(resources).withPropertyName("slicyResourcesDir")
    if (models != null) inputs.dir(models).withPropertyName("slicyModelsDir")
    // one engine per process: every test class gets its own JVM
    forkEvery = 1
    maxHeapSize = "2g"
    testLogging {
        events("failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
