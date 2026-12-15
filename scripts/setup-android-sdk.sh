#!/usr/bin/env bash
# Installs what Slicy is built with from the Android SDK: command line tools, platform,
# build-tools and the NDK. Everything goes into $ANDROID_HOME (default: ~/android-sdk).
#
#   scripts/setup-android-sdk.sh [--without-ndk]
#
# The NDK (more than 2 GB) is only needed to rebuild the slicing engine; the app itself
# builds without it, because the engine library is part of the sources.
set -euo pipefail

WITH_NDK=1
for arg in "$@"; do
  case "$arg" in
    --without-ndk) WITH_NDK=0 ;;
    *) echo "usage: $0 [--without-ndk]" >&2; exit 2 ;;
  esac
done

ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
CMDLINE_TOOLS_ZIP="commandlinetools-linux-17093898_latest.zip"
PLATFORM="platforms;android-36"
# the version that the Android Gradle plugin in gradle/libs.versions.toml works with
BUILD_TOOLS="build-tools;35.0.0"
NDK="ndk;28.2.13676358"

mkdir -p "$ANDROID_HOME/cmdline-tools"
if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  tmp="$(mktemp -d)"
  curl -fL --retry 4 -o "$tmp/cmdline-tools.zip" \
    "https://dl.google.com/android/repository/$CMDLINE_TOOLS_ZIP"
  unzip -q "$tmp/cmdline-tools.zip" -d "$tmp"
  rm -rf "$ANDROID_HOME/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -rf "$tmp"
fi

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null || true
PACKAGES=("platform-tools" "$PLATFORM" "$BUILD_TOOLS")
if [ "$WITH_NDK" = 1 ]; then
  PACKAGES+=("$NDK")
fi
"$SDKMANAGER" --sdk_root="$ANDROID_HOME" "${PACKAGES[@]}"

echo "Android SDK ready in $ANDROID_HOME"
if [ "$WITH_NDK" = 1 ]; then
  echo "NDK: $ANDROID_HOME/ndk/${NDK#ndk;}"
fi
