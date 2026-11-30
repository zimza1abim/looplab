#!/bin/sh
# Builds Gifski (AGPL-3.0) as a static library for Android arm64 and puts it where the app's
# CMake build looks for it. Needs rustup with the aarch64-linux-android target:
#   brew install rustup && rustup default stable && rustup target add aarch64-linux-android
set -eu
cd "$(dirname "$0")/.."
PATH="/opt/homebrew/opt/rustup/bin:$HOME/.cargo/bin:$PATH"
src=.gifski-src
[ -d "$src/.git" ] || git clone --depth 1 https://github.com/ImageOptim/gifski.git "$src"
(cd "$src" && cargo rustc --release --lib --no-default-features --features gifsicle \
    --target aarch64-linux-android --crate-type staticlib)
dest=app/src/main/cpp/third_party/gifski
mkdir -p "$dest/arm64-v8a"
cp "$src/target/aarch64-linux-android/release/libgifski.a" "$dest/arm64-v8a/"
cp "$src/gifski.h" "$src/LICENSE" "$dest/"
ls -la "$dest/arm64-v8a"
