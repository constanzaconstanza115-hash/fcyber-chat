# Embedded Tor: tor-android 0.2.1 rebuilt with Arti 2.9

## Why

The app embeds Tor through `io.github.androidpoet:tor` 0.2.1 (tor-kmp). That release links
`arti-client` 0.47.0 (Arti 2.7.0). Arti 2.8 and 2.9 fixed several security issues, among them
TROVE-2026-073 (a directory-manager panic reachable from consensus validity times). tor-kmp builds
its Rust core with `panic = "abort"`, so a panic in Arti closes the whole app. There is no upstream
release with the newer Arti yet.

## What changed

Only the native library `libtorkmp.so` inside the `tor-android` AAR:

- Source: tor-kmp tag `v0.2.1` (commit 991d6c0), `native/` crate.
- `native/Cargo.toml`: `arti-client` and `tor-rtcompat` pinned to `=0.49.0` instead of `=0.47.0`.
  Nothing else in the Rust or Kotlin code changed. The Rust code compiled unchanged.
- `native/Cargo.lock`: refreshed only with `cargo update -p arti-client -p tor-rtcompat`.
- `classes.jar`, `AndroidManifest.xml`, `proguard.txt` and `R.txt` are copied byte-for-byte from the
  published `tor-release.aar` (sha256 91b91d4a...a4aea).
- Only the two ABIs the app ships (arm64-v8a, armeabi-v7a) are included.

Checks made on the result:

- Both ABIs export the same 40 dynamic symbols (JNI entry points) as the published library.
- Same PT_LOAD alignment as the published library (16 KB on arm64-v8a).

The resulting package lives in `third_party/maven/` as version `0.2.1-arti0.49`. The `.aar`
itself (6.5 MB) is NOT in git: the repository refuses files over 1 MB. A fresh checkout has to
rebuild it with the steps below. A Rust rebuild may not be byte-identical, so if Gradle reports a
checksum mismatch, check the rebuilt library (same exports, Arti 0.49) and update the sha256 in
`gradle/verification-metadata.xml`. Gradle swaps it in
for `tor-android` (`app/build.gradle.kts`, `dependencySubstitution`). Its sha256 is pinned in
`gradle/verification-metadata.xml`.

## How to rebuild

The recipe files are in `third_party/tor-arti/`: `Dockerfile`, `build.sh`, and the exact
`Cargo.toml` and `Cargo.lock` that were used.

1. `git clone --branch v0.2.1 https://github.com/AndroidPoet/tor-kmp src`
2. Copy `tor-arti/Cargo.toml` and `tor-arti/Cargo.lock` over `src/native/`.
3. `docker build -t arti-build third_party/tor-arti`
4. `docker run --rm -v <path>/src:/src -v <path>/third_party/tor-arti:/build:ro arti-build bash /build/build.sh`
5. Take `src/native/target/<triple>/release/libtorkmp.so` for `aarch64-linux-android` and
   `armv7-linux-androideabi`, and put them into `jni/arm64-v8a/` and `jni/armeabi-v7a/` of the
   published `tor-release.aar`.

Toolchain: Rust 1.93.0, Android NDK r28c, cargo-ndk 4.1.2, `--platform 31`.

## When to drop this

As soon as tor-kmp publishes a release with Arti 2.9 or newer: delete `third_party/maven/`, this
file, `third_party/tor-arti/`, the repository entry in `settings.gradle.kts` and the substitution
in `app/build.gradle.kts`, then bump `tor` in `libs.versions.toml`.
