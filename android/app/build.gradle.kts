// The nogms build ONLY (owner decision E3, 2026-11-07): no Google Play services, no FCM, no `play`
// flavour. App Bundle output, targetSdk 36 / minSdk 31 (E7), 16 KB page alignment checked below.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.fcyber.chat.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.fcyber.chat.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 38
        versionName = "0.38.0-dev"
        // Keeps the distributed debug APK small (one real ABI, not all four). Deliberately NOT
        // `-Pandroid.injected.build.abi=...` on the command line -- that flag is Android Studio's
        // own "fast deploy to a connected device" switch, and it makes AGP mark the APK
        // android:testOnly="true", which real devices (and even `adb install` without `-t`)
        // refuse to install outside that IDE flow. This filter has the same size effect with none
        // of that side effect.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false // enable + add R8 rules once the app has real screens (task A9+)
            // Audit 2026-11-12: the distributed APK used to be the DEBUG build -- debuggable, so
            // anyone with the unlocked phone and a USB cable could read the app's private files
            // (`run-as`). This release build is not debuggable. It is signed with the SAME key the
            // debug builds used on this machine (~/.android/debug.keystore) on purpose: a new key
            // would make every installed phone refuse the update and force an uninstall, which
            // destroys the user's identity and contacts. Move to a dedicated release key (kept
            // backed up) before any public release / Play Store -- that change needs one reinstall.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources {
            excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll")
        }
        jniLibs {
            // Exclude the testing-only native (A8) and legacy packaging off so 16 KB alignment
            // (A10/C2) is preserved -- see checkElfAlignment below.
            excludes += setOf("**/libsignal_jni_testing.so")
            useLegacyPackaging = false
        }
    }
}

dependencies {
    implementation(project(":core:wire"))
    implementation(project(":core:crypto"))
    implementation(project(":core:store"))
    implementation(project(":core:net"))
    implementation(project(":feature:messaging"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:qr"))
    implementation(project(":feature:company"))
    implementation(project(":feature:chat"))
    implementation(project(":feature:safety"))
    implementation(project(":feature:settings"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // Transitive-visibility fix, same pattern as :core:store/:core:net (A6/A8): :core:crypto
    // declares libsignal as `implementation`, invisible to :app's own ChatSession.kt. Same for
    // sqlcipher-android (:core:store needs SqlStores.db's own SQLiteDatabase type visible here).
    implementation(libs.libsignal.android)
    implementation(libs.sqlcipher.android)

    // WebRTC engine for the live voice call (:app owns it -- it needs a real Context/audio device).
    implementation(libs.stream.webrtc)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    // Only the small icons-core artifact (Add/Settings/Info/ArrowBack live there), never
    // material-icons-extended: it bundles ~2000 icons as Kotlin classes, and without R8 shrinking
    // (isMinifyEnabled = false) every one of them ships in the dex -- found 2026-11-09, added
    // ~33MB to the debug APK for 2 icons (Chat, QrCode) that aren't in icons-core. Those two get
    // their own small vector drawables instead (res/drawable/ic_*.xml).
    implementation(libs.compose.material.icons.core)

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// PRODUCTION_PLAN.md A2: "Gradle task checkElfAlignment: fails if any 64-bit .so in the built APK
// has PT_LOAD alignment < 0x4000." ELF parsing only (no external tool), reads each .so's program
// headers directly. Runs over the merged native libs directory for a given variant.
abstract class CheckElfAlignmentTask : DefaultTask() {
    @get:org.gradle.api.tasks.InputFiles
    abstract val nativeLibDirs: org.gradle.api.file.ConfigurableFileCollection

    @get:org.gradle.api.tasks.Input
    abstract val targetAbis: org.gradle.api.provider.ListProperty<String>

    @TaskAction
    fun run() {
        var checked = 0
        var failed = 0
        nativeLibDirs.asFileTree.matching { include("**/*.so") }.forEach { so ->
            val abi = so.parentFile.name
            if (abi !in targetAbis.get()) return@forEach
            checked++
            val bytes = so.readBytes()
            val is64 = bytes.size > 4 && bytes[4] == 2.toByte() // EI_CLASS == ELFCLASS64
            if (!is64) return@forEach
            val phoff = readLe64(bytes, 32)
            val phentsize = readLe16(bytes, 54)
            val phnum = readLe16(bytes, 56)
            var minAlign = Long.MAX_VALUE
            for (i in 0 until phnum) {
                val base = (phoff + i.toLong() * phentsize).toInt()
                val pType = readLe32(bytes, base)
                if (pType != 1) continue // PT_LOAD
                val align = readLe64(bytes, base + 48)
                if (align > 0 && align < minAlign) minAlign = align
            }
            if (minAlign != Long.MAX_VALUE && minAlign < 0x4000) {
                failed++
                logger.error("16 KB alignment FAILED: ${so.path} (abi=$abi, PT_LOAD align=0x${minAlign.toString(16)})")
            }
        }
        logger.lifecycle("checkElfAlignment: checked $checked 64-bit .so file(s), $failed failed")
        if (failed > 0) throw GradleException("$failed native .so file(s) are not 16 KB page aligned (Play rule, D2)")
    }

    private fun readLe16(b: ByteArray, off: Int) = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    private fun readLe32(b: ByteArray, off: Int): Int {
        var v = 0
        for (i in 0 until 4) v = v or ((b[off + i].toInt() and 0xFF) shl (8 * i))
        return v
    }
    private fun readLe64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = v or ((b[off + i].toLong() and 0xFF) shl (8 * i))
        return v
    }
}

tasks.register<CheckElfAlignmentTask>("checkElfAlignment") {
    group = "verification"
    description = "Fails if any 64-bit native library is not 16 KB page aligned (PRODUCTION_PLAN.md D2, A2)."
    targetAbis.set(listOf("arm64-v8a", "x86_64"))
    // Populated once a variant has been assembled; points at the merged jniLibs dir.
    nativeLibDirs.setFrom(layout.buildDirectory.dir("intermediates/merged_native_libs"))
}
