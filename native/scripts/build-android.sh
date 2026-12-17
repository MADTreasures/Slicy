#!/usr/bin/env bash
# Builds the slicing engine (libslicy.so) for Android and copies it into the app module.
#
#   native/scripts/fetch-sources.sh
#   native/scripts/build-android-deps.sh [abi]  (default abi: arm64-v8a)
#   native/scripts/build-android.sh [abi]       (includes build-occt.sh android [abi], cached)
#
# Requires native/scripts/fetch-sources.sh and native/scripts/build-android-deps.sh to
# have been run before. Environment variables are the same as for build-android-deps.sh;
# SLICY_BUILD_DIR selects the build directory (default $SLICY_WORK_DIR/build/android-<abi>).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${SLICY_WORK_DIR:-$ROOT/.work}"
case "$WORK" in /*) ;; *) WORK="$PWD/$WORK" ;; esac
ABI="${1:-arm64-v8a}"
API="${SLICY_ANDROID_API:-28}"
JOBS="${JOBS:-$(nproc)}"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/28.2.13676358}"

PREFIX="$WORK/android/$ABI/prefix"
BUILD="${SLICY_BUILD_DIR:-$WORK/build/android-$ABI}"
OUT="$ROOT/../app/src/main/jniLibs/$ABI"

if [ ! -f "$PREFIX/.stamps/cgal" ]; then
    echo "Third party libraries are missing. Run native/scripts/build-android-deps.sh $ABI first." >&2
    exit 1
fi

"$ROOT/scripts/build-occt.sh" android "$ABI"

LAUNCHER=()
if command -v ccache > /dev/null 2>&1; then
    LAUNCHER=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
fi

cmake -S "$ROOT" -B "$BUILD" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM="android-$API" \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS=-g0 \
    -DCMAKE_CXX_FLAGS=-g0 \
    -DCMAKE_FIND_ROOT_PATH="$PREFIX" \
    -DSLICY_OCCT_DIR="$WORK/android/$ABI/occt" \
    -DSLICY_BBS_DIR="$WORK/src/BambuStudio" \
    -DSLICY_STATIC_DEPS=ON \
    -DZLIB_USE_STATIC_LIBS=ON \
    "${LAUNCHER[@]}"

cmake --build "$BUILD" -j "$JOBS" --target slicy slicy_cli

mkdir -p "$OUT"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded -o "$OUT/libslicy.so" "$BUILD/libslicy.so"
echo "Installed $OUT/libslicy.so ($(stat -c %s "$OUT/libslicy.so") bytes)"
