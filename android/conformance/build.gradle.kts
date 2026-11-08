// Runs the shared vector files (PRODUCTION_PLAN.md B.1.3) against :core:wire and :core:crypto, and
// the Node<->JVM interop harness. Android-library (not pure JVM) only so it can depend on
// :core:crypto's AAR; all real work happens in its local (JVM) unit tests, never on a device.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.fcyber.chat.conformance"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    testImplementation(project(":core:wire"))
    testImplementation(project(":core:crypto"))
    testImplementation(libs.libsignal.client) // desktop native for JVM tests (A12)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
