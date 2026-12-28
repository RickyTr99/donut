#!/bin/sh
# Builds the APK. It holds no game code: the app makes it on the device, from the player's copy (see GameBuilder.java).
# Usage: ANDROID_HOME=... ./build.sh [debug|release]
set -eu
variant=${1:-debug}
case $variant in debug) task=assembleDebug ;; release) task=assembleRelease ;; *) echo "Usage: build.sh [debug|release]" >&2; exit 2 ;; esac
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
here=$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })  # -W: Git Bash on Windows
export ANDROID_HOME ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/29.0.14206865}"
command -v cmake >/dev/null || PATH="$(cd "$ANDROID_HOME/cmake/3.31.6/bin" && pwd):$PATH"
python=python3; python3 -c "" 2>/dev/null || python=python  # on Windows python3 may be a link to the Store
stage="$here/android/stage"
llvm=$(ls -d "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/)

# 1. The engine, the recompiler and the code written by hand. The prefix map keeps the paths of this computer out.
cmake -S "$here/game" -B "$here/build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_shared \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DREXGLUE_ENABLE_LTO=ON -DREXGLUE_ENABLE_TRACY=OFF \
    -DREXGLUE_OUTPUT_DIR="$here/build/out" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="-ffile-prefix-map=$here/=" -DCMAKE_CXX_FLAGS="-ffile-prefix-map=$here/="
cmake --build "$here/build" --target rexruntime SDL3-shared simpsons_art rexglue game_object

# 2. The libraries, and what the app builds the game with.
libs="$stage/lib/arm64-v8a"
rm -rf "${stage:?}/assets" "${stage:?}/lib"
mkdir -p "$libs"
for name in rexruntime SDL3 simpsons_art; do
    "$llvm"/bin/llvm-strip* --strip-unneeded -o "$libs/lib$name.so" "$here/build/out/lib$name.so"
done
cp "$llvm/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$libs/"
"$python" "$here/game/tools/pack.py" --ndk "$ANDROID_NDK_HOME" --build "$here/build" \
    --packages "$stage/packages" --assets "$stage/assets" --libs "$libs"

# 3. The app.
cd "$here/android"
sh ./gradlew ":app:$task" --console=plain
echo "APK: android/app/build/outputs/apk/$variant/app-$variant.apk"
