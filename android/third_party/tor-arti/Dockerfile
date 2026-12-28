FROM rust:1.93-bookworm
RUN apt-get update && apt-get install -y --no-install-recommends unzip curl && rm -rf /var/lib/apt/lists/*
RUN curl -sSfL -o /tmp/ndk.zip https://dl.google.com/android/repository/android-ndk-r28c-linux.zip \
 && unzip -q /tmp/ndk.zip -d /opt && rm /tmp/ndk.zip
ENV ANDROID_NDK_HOME=/opt/android-ndk-r28c
RUN rustup target add aarch64-linux-android armv7-linux-androideabi
RUN cargo install cargo-ndk --version 4.1.2 --locked
RUN rustup toolchain install 1.93.0 --profile minimal --target aarch64-linux-android --target armv7-linux-androideabi
