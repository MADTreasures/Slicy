#!/usr/bin/env bash
# Looks at a finished APK: signature, manifest, contents, alignment.
# usage: check-apk.sh <apk>
set -u
APK="$1"
BT=/opt/android-sdk/build-tools/36.0.0
echo "== file"; ls -la "$APK"; sha256sum "$APK"
echo "== signature"
"$BT/apksigner" verify --verbose --print-certs --min-sdk-version 28 "$APK" 2>&1 | grep -v "Picked up" | grep -E "Verifies|Verified using|certificate DN|SHA-256 digest|WARNING|ERROR|key algorithm|key size" | head -20
echo "== manifest"
"$BT/aapt2" dump badging "$APK" 2>/dev/null | grep -E "^package|^sdkVersion|^targetSdkVersion|^uses-permission|^application-label:|^application-label-de|^native-code|^locales|^uses-feature|^application-debuggable|^launchable-activity|^uses-gl-es" | cut -c1-200
"$BT/aapt2" dump xmltree --file AndroidManifest.xml "$APK" 2>/dev/null | grep -E "debuggable|allowBackup|usesCleartextTraffic|extractNativeLibs|networkSecurityConfig|largeHeap|testOnly" | sed 's/^ *//' | cut -c1-160
echo "== contents (without res/ and kotlin metadata)"
unzip -l "$APK" | awk 'NR>3 && $4 !~ /^res\// && $4 !~ /^kotlin\// && $4 !~ /^META-INF\/.*\.version$/ && $4 !~ /^META-INF\/androidx/ {printf "%10s  %s\n",$1,$4}' | head -60
echo "   res/ entries: $(unzip -l "$APK" | awk '$4 ~ /^res\//' | wc -l), total entries: $(unzip -l "$APK" | tail -1)"
echo "== native library identical to the one in the sources?"
unzip -p "$APK" lib/arm64-v8a/libslicy.so | sha256sum | cut -c1-64
sha256sum /home/user/Slicy/app/src/main/jniLibs/arm64-v8a/libslicy.so | cut -c1-64
echo "== alignment (16 KB pages for native libraries)"
"$BT/zipalign" -c -P 16 -v 4 "$APK" 2>&1 | grep -E "lib/|Verification|FAILED|BAD" | head -8
echo "== stored uncompressed?"
unzip -v "$APK" lib/arm64-v8a/libslicy.so | sed -n 4p
