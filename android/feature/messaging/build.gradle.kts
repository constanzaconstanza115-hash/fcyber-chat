// Disappearing-message engine (port of disappear.ts), in-memory message holder with zeroization
// (PRODUCTION_PLAN.md B.1, A9). No message text ever persisted (core:store has no message tables).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.fcyber.chat.feature.messaging"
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
    implementation(project(":core:net"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
