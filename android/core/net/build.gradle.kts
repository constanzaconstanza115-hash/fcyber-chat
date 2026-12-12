// WSS client only: OkHttp WebSocket, challenge-signature auth, reconnect/backoff, offline queue
// (PRODUCTION_PLAN.md B.1, A8). Depends on :core:crypto only to sign the auth challenge -- never
// imports libsignal/BC directly itself.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.fcyber.chat.core.net"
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
    implementation(project(":core:wire"))
    implementation(project(":core:crypto"))
    // :core:crypto declares this as `implementation`, so it is not transitively visible here
    // (same note as :core:store, A6) -- needed for the HybridIdentity/IdentityKeyPair types this
    // module's public API surface uses, not for any crypto operation of its own.
    implementation(libs.libsignal.android)
    implementation(libs.okhttp)
    // Post-quantum TLS (X25519MLKEM768) for the relay transport: Bouncy Castle JSSE, used as an explicit provider object (never registered system-wide).
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.tls)
    implementation(libs.kotlinx.coroutines.android)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(libs.libsignal.client)
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Absolute path to the real A7 server's entry point, so the JVM interop tests can spawn it
    // as a subprocess (`node <this file>`) the same way packages/server's own no-logs test does.
    systemProperty("chat.serverMainTs", rootProject.projectDir.parentFile.resolve("packages/server/src/main.ts").absolutePath)
}
