// Pure Kotlin/JVM module: wire-format byte/JSON encoding only (PRODUCTION_PLAN.md B.1.2, W1-W12).
// No crypto calls except SHA-256 via java.security -- never import libsignal or Bouncy Castle here
// (enforced later by a static check, PRODUCTION_PLAN.md B.1 "Static check").
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation(libs.junit5.jupiter)
    // Recent Gradle versions no longer pull this in automatically.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Test-only, to read the shared conformance vectors (spec/vectors, *.json files, nested
    // arrays/objects -- FlatJson in main sources deliberately only handles the flat wire
    // structures). Never shipped in the app. Apache-2.0, docs/PINS.md.
    testImplementation("com.google.code.gson:gson:2.15.0")
}

tasks.test {
    useJUnitPlatform()
    // Absolute path to the shared conformance vectors (C:\Chat\spec\vectors), so tests don't
    // depend on a fragile relative path from whatever directory Gradle happens to run tests in.
    systemProperty("chat.vectorsDir", rootProject.projectDir.parentFile.resolve("spec/vectors").absolutePath)
}
