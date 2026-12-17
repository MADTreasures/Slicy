#!/usr/bin/env bash
# Builds the slicing engine with its command line test tool for the PC (Linux). This is how
# the engine is developed and tested without a phone:
#
#   native/scripts/fetch-sources.sh
#   native/scripts/build-host.sh              # includes build-occt.sh host (cached)
#   native/.work/build/host/slicy_cli step-convert model.step model.slicystep
#   native/scripts/bundle-resources.py native/.work/src/BambuStudio/resources native/.work/resources
#   native/.work/build/host/slicy_cli --resources native/.work/resources --data /tmp/slicy-data \
#       add model.stl slice model.gcode.3mf
#
# Needed packages (Debian/Ubuntu names):
#   git cmake ninja-build g++ default-jdk libboost-all-dev libtbb-dev libcgal-dev libgmp-dev libmpfr-dev
#   libnlopt-cxx-dev libnoise-dev libpng-dev libexpat1-dev libcereal-dev zlib1g-dev
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${SLICY_WORK_DIR:-$ROOT/.work}"
case "$WORK" in /*) ;; *) WORK="$PWD/$WORK" ;; esac
BUILD="${SLICY_BUILD_DIR:-$WORK/build/host}"
JOBS="${JOBS:-$(nproc)}"

if [ ! -d "$WORK/src/BambuStudio/src/libslic3r" ]; then
    echo "The slicer sources are missing. Run native/scripts/fetch-sources.sh first." >&2
    exit 1
fi

"$ROOT/scripts/build-occt.sh" host

LAUNCHER=()
if command -v ccache > /dev/null 2>&1; then
    LAUNCHER=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
fi

# SLICY_WORK_DIR selects the directory with the sources and dependencies (default native/.work),
# SLICY_BUILD_DIR the build directory (default $SLICY_WORK_DIR/build/host); together they let a second
# checkout build against the same sources without touching this one's build.
# SLICY_BUILD_JNI also builds the bridge to Java as $BUILD/libslicy.so (needs a JDK); the tests
# of the Gradle module "engine" use it:  ./gradlew :engine:test -PslicyHostLib=$BUILD
cmake -S "$ROOT" -B "$BUILD" -G Ninja -DCMAKE_BUILD_TYPE=Release -DSLICY_BUILD_JNI=ON \
    -DSLICY_OCCT_DIR="$WORK/host/occt" \
    -DSLICY_BBS_DIR="$WORK/src/BambuStudio" "${LAUNCHER[@]}"
cmake --build "$BUILD" -j "$JOBS" --target slicy_cli slicy
echo "Built $BUILD/slicy_cli and $BUILD/libslicy.so"
