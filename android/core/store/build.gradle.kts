// SQLCipher database + Android Keystore wrapping key (PRODUCTION_PLAN.md B.2, A6). No message
// tables in this phase -- identity, sessions, prekeys, contacts/pins, settings only.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.fcyber.chat.core.store"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        jniLibs {
            excludes += setOf("**/libsignal_jni_testing.so")
        }
    }
}

dependencies {
    implementation(project(":core:wire"))
    implementation(project(":core:crypto"))
    // :core:crypto declares this as `implementation`, so it is not transitively visible here;
    // :core:store's own store classes implement the same libsignal interfaces directly.
    implementation(libs.libsignal.android)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
