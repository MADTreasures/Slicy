// Communication with the printer over the local network (discovery, MQTT, FTPS, camera).
// Plain Kotlin/JVM without Android dependencies, so that it can be tested on a PC
// against local test servers.
plugins {
    alias(libs.plugins.kotlin.jvm)
    // Stand-in camera services (src/testFixtures), also for the tests of other modules:
    // testImplementation(testFixtures(project(":printerlink")))
    `java-test-fixtures`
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
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.conscrypt.openjdk)
}

tasks.test {
    // Integration tests against local test servers are enabled with -PprinterlinkIt=<config file>
    val itConfig = providers.gradleProperty("printerlinkIt").orNull
    if (itConfig != null) {
        systemProperty("printerlink.it", itConfig)
        // what the servers answer is not an input Gradle knows about: always run these for real
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
    // Optional: a directory with recorded status reports (*.json) to run the status parser on
    val samples = providers.gradleProperty("printerlinkSamples").orNull
    if (samples != null) systemProperty("printerlink.samples", samples)
    inputs.property("printerlinkIt", itConfig ?: "")
    // Only concerns the TLS implementation of the JDK (not Android's): it would not keep the
    // session tickets of the vsftpd test server (unlimited lifetime) and then could not resume
    // the session for the FTPS data connection. Without tickets it resumes by session id.
    systemProperty("jdk.tls.client.enableSessionTicketExtension", "false")
    // Lets a test install a security manager that only records which hosts the code connects
    // to (the camera privacy tests); none is installed otherwise.
    jvmArgs("-Djava.security.manager=allow")
    inputs.property("printerlinkSamples", samples ?: "")
    testLogging {
        events("failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
