pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Lets Gradle auto-download a JDK 21 toolchain for compilation (libsignal is built for Java
    // 21 - PRODUCTION_PLAN.md A7); this machine's JAVA_HOME is JDK 17, used to run Gradle itself.
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.9.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Signal publishes libsignal-android/libsignal-client ONLY here, not on Maven Central
        // (PRODUCTION_PLAN.md A1/A2: Maven Central is stale at 0.86.5). Content filter so this
        // repo is used for nothing else -- a compromised or spoofed package under a different
        // group could otherwise be pulled from here by mistake.
        maven {
            url = uri("https://build-artifacts.signal.org/libraries/maven/")
            content { includeGroup("org.signal") }
        }
        // 2026-12-28 (10th audit): tor-kmp 0.2.1 ships Arti 2.7 (arti-client 0.47), missing the Arti
        // 2.8/2.9 security fixes, and upstream has not released since. This folder holds the SAME
        // tor-android 0.2.1 package with only libtorkmp.so rebuilt against arti-client 0.49 (Arti 2.9).
        // Rebuild recipe: third_party/TOR_ARTI_REBUILD.md. Content filter: this folder can serve
        // nothing but that one patched version.
        maven {
            url = uri("third_party/maven")
            content { includeVersion("io.github.androidpoet", "tor-android", "0.2.1-arti0.49") }
        }
    }
}

rootProject.name = "fcyber-chat"

include(
    ":app",
    ":core:wire",
    ":core:crypto",
    ":core:store",
    ":core:net",
    ":feature:messaging",
    ":feature:onboarding",
    ":feature:qr",
    ":feature:company",
    ":feature:chat",
    ":feature:safety",
    ":feature:settings",
    ":conformance",
)
