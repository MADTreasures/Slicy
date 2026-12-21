#!/usr/bin/env bash
# Checks what a linked library imports; native/scripts/build-android.sh runs it on libslicy.so
# before it installs it into the app:
#
#   native/scripts/check-imports.sh <library.so> [nm]
#
# The library must not import a function that reaches the network, or that starts a program that
# could (native/scripts/network-names.sh). Some of the static libraries it is linked from do refer
# to such functions (the syslog backend of Boost.Log, the post-processing scripts of Bambu
# Studio); only the final link shows whether one of them is kept. Names are compared as
# occt/check-symbols.sh compares them. [nm] reads the dynamic symbols (default: llvm-nm of the
# Android NDK). Exit status: 0 passed, 1 a forbidden import, 2 a tool failed.
set -euo pipefail

if [ $# -lt 1 ] || [ $# -gt 2 ]; then
    echo "usage: check-imports.sh <library.so> [nm]" >&2
    exit 2
fi
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LIB="$1"
if [ $# -eq 2 ]; then
    NM="$2"
else
    SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
    NDK="${ANDROID_NDK_HOME:-$SDK/ndk/28.2.13676358}"
    NM="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm"
fi
export LC_ALL=C
# the names of the functions (NETWORK)
. "$HERE/network-names.sh"

ERRORS="$(mktemp)"
trap 'rm -f "$ERRORS"' EXIT
# lines "<type> <name>[@<version>]" of the names the library needs from other libraries
LISTED="$("$NM" -D --undefined-only "$LIB" 2> "$ERRORS")" || { cat "$ERRORS" >&2; exit 2; }
IMPORTS="$(echo "$LISTED" | awk 'NF >= 2 && $(NF - 1) ~ /^[A-Za-z]$/ { print $NF }')"
# an nm that does not understand the file may list nothing and so let everything pass
if [ -z "$IMPORTS" ]; then
    cat "$ERRORS" >&2
    echo "error: $NM listed no imports of $LIB" >&2
    exit 2
fi

FOUND="$(echo "$IMPORTS" | awk -v re="^($NETWORK)\$" '{
    name = $0
    sub(/@.*$/, "", name)
    sub(/^_+/, "", name)
    sub(/_chk[0-9]*$/, "", name)
    if (name ~ re) print "  " $0
}')"
if [ -n "$FOUND" ]; then
    echo "error: $LIB imports functions that reach the network, or start programs that could:" >&2
    echo "$FOUND" >&2
    exit 1
fi
echo "No network functions among the $(echo "$IMPORTS" | wc -l) imports of $LIB."
