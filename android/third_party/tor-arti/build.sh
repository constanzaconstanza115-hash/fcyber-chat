set -e
cd /src/native
export RUSTUP_TOOLCHAIN=1.93.0
true
grep -A1 '^name = "arti-client"' Cargo.lock
grep -A1 '^name = "sysinfo"' Cargo.lock || true
cargo ndk --platform 31 -t arm64-v8a -t armeabi-v7a build --locked --release --features jni -j 8
ls -la target/aarch64-linux-android/release/libtorkmp.so target/armv7-linux-androideabi/release/libtorkmp.so
