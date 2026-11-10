// Compose screen module: chat (PRODUCTION_PLAN.md B.1, A9).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.fcyber.chat.feature.chat"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
    }

    buildFeatures {
        compose = true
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
    implementation(project(":feature:messaging"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    // Only the small icons-core artifact (Send lives there); material-icons-extended bundles
    // ~2000 icons as Kotlin classes and without R8 shrinking adds ~33MB to the debug APK for
    // icons not in core (found 2026-11-09, app/build.gradle.kts) -- Mic/Camera/Image get their
    // own small vector drawables instead (res/drawable/ic_*.xml).
    implementation(libs.compose.material.icons.core)

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
