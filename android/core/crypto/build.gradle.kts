// The ONLY module that imports libsignal and Bouncy Castle (PRODUCTION_PLAN.md B.1, B.1.2 static
// check). Android library so :app can use libsignal-android at runtime; local unit tests run on
// the desktop JVM using libsignal-client's bundled Windows native (A12), so Opus's crypto review
// and the conformance vectors can run without a device or emulator.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.fcyber.chat.core.crypto"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        // libsignal-client's jar also carries desktop natives (used only by JVM unit tests);
        // exclude them from anything that could end up in a shipped artifact (PRODUCTION_PLAN A9).
        resources {
            excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll")
        }
        jniLibs {
            // Exclude the testing-only native (A8): never ship it.
            excludes += setOf("**/libsignal_jni_testing.so")
        }
    }
}

dependencies {
    implementation(project(":core:wire"))

    // Runtime (Android): the AAR with JNI .so per ABI.
    implementation(libs.libsignal.android)
    implementation(libs.bouncycastle.prov)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // Local JVM unit tests only: libsignal-client's jar includes a Windows x64 native (A12), so
    // the hybrid layer and conformance vectors can be tested on this PC without an emulator.
    testImplementation(libs.libsignal.client)
    testImplementation(libs.bouncycastle.prov)
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    // Recent Gradle versions no longer pull this in automatically (same issue as :core:wire, A3).
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Test-only, to read the shared conformance vectors (spec/vectors, spike/vectors) and the NIST
    // ACVP JSON files. Never shipped in the app. Apache-2.0, docs/PINS.md.
    testImplementation("com.google.code.gson:gson:2.15.0")
}

tasks.withType<Test> {
    useJUnitPlatform()
    systemProperty("chat.vectorsDir", rootProject.projectDir.parentFile.resolve("spec/vectors").absolutePath)
    systemProperty("chat.spikeVectorsDir", rootProject.projectDir.parentFile.resolve("spike/vectors").absolutePath)
}
