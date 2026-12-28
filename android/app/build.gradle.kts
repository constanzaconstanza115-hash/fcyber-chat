// The nogms build ONLY (owner decision E3, 2026-11-07): no Google Play services, no FCM, no `play`
// flavour. App Bundle output, targetSdk 36 / minSdk 31 (E7), 16 KB page alignment checked below.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing (owner 2026-11-29): the credentials live in `keystore.properties` at the android/
// project root, which is git-ignored because it holds the keystore password -- it is NEVER committed
// (see keystore.properties.example for the keys the owner fills in). When that file is absent -- a
// fresh checkout, CI, another machine, or before the owner has created the key -- the release build
// falls back to the debug key exactly as before, so the build never breaks for lack of the key.
// WARNING: switching from the debug key to this release key makes every ALREADY-installed phone
// refuse the update and need an uninstall+reinstall (losing that phone's identity and contacts), so
// it is done once, now, while only the test phones exist. The App Links fingerprint in the server's
// assetlinks.json must then be updated to this key's SHA-256, or tapped invite links stop opening.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val hasReleaseKeystore = keystorePropsFile.exists() && keystoreProps.getProperty("storeFile") != null

android {
    namespace = "com.fcyber.chat.app"
    compileSdk = 37
    // 2026-12-26: with an NDK present AGP strips debug symbols from the bundled .so files. Without it
    // (before) libsignal_jni.so shipped with 114 MB of debug info -> a 174 MB APK that every phone had
    // to download over Tor on each update. Used ONLY to strip; the app compiles no native code itself.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.fcyber.chat.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 106
        versionName = "0.106.0-dev"
        // Keeps the distributed debug APK small (one real ABI, not all four). Deliberately NOT
        // `-Pandroid.injected.build.abi=...` on the command line -- that flag is Android Studio's
        // own "fast deploy to a connected device" switch, and it makes AGP mark the APK
        // android:testOnly="true", which real devices (and even `adb install` without `-t`)
        // refuse to install outside that IDE flow. This filter has the same size effect with none
        // of that side effect.
        // Owner 2026-12-01: a 32-bit phone (moto g play 2023, armeabi-v7a only) could not install the
        // arm64-only APK. The ABI split below builds ONE APK PER ABI (each as small as the old
        // arm64-only one) instead of a universal APK twice the size.
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    signingConfigs {
        // Only declared when the owner's keystore.properties is present; otherwise the release build
        // falls back to the debug key below (see the top-of-file note).
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false // enable + add R8 rules once the app has real screens (task A9+)
            // Audit 2026-11-12: the distributed APK used to be the DEBUG build -- debuggable, so
            // anyone with the unlocked phone and a USB cable could read the app's private files
            // (`run-as`). This release build is not debuggable. Signing: the dedicated release key
            // from keystore.properties when present, otherwise the debug key (so a checkout without
            // the keystore still builds). The owner creates that key once -- see the top-of-file note
            // for the uninstall/assetlinks consequences of the first switch away from the debug key.
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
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
            excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll", "META-INF/LICENSE.md", "META-INF/NOTICE.md") // bctls/bcutil/bcprov each ship one; license text only
        }
        jniLibs {
            // Exclude the testing-only native (A8).
            excludes += setOf("**/libsignal_jni_testing.so")
            // 2026-12-26: compressed inside the APK (Android extracts them at install). The update is
            // downloaded over Tor, so download size matters far more than the few MB of extra install
            // space. The .so files keep their 16 KB PT_LOAD alignment (checkElfAlignment checks the ELF
            // itself), which is what 16 KB-page phones need when the library is loaded from disk.
            useLegacyPackaging = true
        }
        dex {
            // Same reason: compress the 36 MB of dex inside the APK (smaller download over Tor).
            useLegacyPackaging = true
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

    // Embedded Tor (Arti) so the app reaches the self-hosted relay's .onion without Orbot. :app owns
    // the Tor instance (needs a Context); tor-okhttp routes RelayClient's WebSocket through it.
    implementation(libs.tor)
    implementation(libs.tor.okhttp)
    // Same Kotlin code as tor-android 0.2.1, native Tor rebuilt with Arti 2.9 (settings.gradle.kts).
    configurations.configureEach {
        resolutionStrategy.dependencySubstitution {
            substitute(module("io.github.androidpoet:tor-android"))
                .using(module("io.github.androidpoet:tor-android:0.2.1-arti0.49"))
                .because("Arti 2.8/2.9 security fixes; upstream 0.2.1 ships Arti 2.7")
        }
    }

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
    // Recent Gradle versions no longer pull this in automatically (same as :core:wire).
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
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
