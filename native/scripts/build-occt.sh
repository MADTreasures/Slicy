#!/usr/bin/env bash
# Builds Open CASCADE Technology (OCCT) 7.6.0, the CAD kernel that Bambu Studio's STEP
# import (libslic3r/Format/STEP.cpp) is written against, as static libraries:
#
#   native/scripts/build-occt.sh host             for the PC (Linux)
#   native/scripts/build-occt.sh android [abi]    for Android (default abi: arm64-v8a)
#
# Only the toolkits the STEP import needs are built, and nothing of what OCCT can use
# besides (X11, OpenGL, FreeType, fontconfig, Tcl/Tk, TBB, FreeImage, VTK, FFmpeg,
# RapidJSON ...): the libraries depend on the C and C++ runtime only, on Android also on
# liblog.
#
# The sources are cloned from the official repository, checked against the pinned commit and
# patched with
#   * the patch Bambu Studio applies to its OCCT (deps/OCCT/0001-OCCT-fix.patch of its source
#     tree, so native/scripts/fetch-sources.sh has to be run before), and
#   * the patches in native/scripts/occt/ (README.md there says what they do and why).
#
# Results:
#   native/.work/src/OCCT              the patched sources (about 350 MB)
#   native/.work/host/occt             headers, libraries, CMake package for the PC
#   native/.work/android/<abi>/occt    the same for Android
# Each of the two takes about 210 MB, its build directory (build/occt beside it) 400 MB.
# A first build takes about 20 minutes with two jobs. A finished build is recognised and not
# repeated; the script then only prints how to use it.
#
# Environment:
#   JOBS                              parallel compile jobs (default 2); about 4100 files
#   OCCT_URL                          clone from another location, e.g. a local mirror
#                                     (a directory has to be given with its absolute path)
#   ANDROID_HOME / ANDROID_NDK_HOME   Android SDK / NDK location (android)
#   SLICY_ANDROID_API                 minimum Android API level (android, default 28)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${SLICY_WORK_DIR:-$ROOT/.work}"
JOBS="${JOBS:-2}"

TAG="V7_6_0"
COMMIT="80ffc5f84dae96de6ed093d3e5d2466a9e368b27"
URL="${OCCT_URL:-https://github.com/Open-Cascade-SAS/OCCT}"
SRC="$WORK/src/OCCT"

# Bambu Studio's patch as it is in the pinned Bambu Studio version (fetch-sources.sh)
BBS_PATCH="$WORK/src/BambuStudio/deps/OCCT/0001-OCCT-fix.patch"
BBS_PATCH_SHA256="19612fa2f76f549ee03699a46963bc81956cd6d8278cd93ad8822729638e22b7"

# What STEP.cpp uses directly. OCCT's build adds the toolkits these depend on.
TOOLKITS="TKXDESTEP;TKMesh"

# Everything that gets built, in the order static linking needs (each library before the
# ones it depends on). It is the list libslic3r's CMakeLists.txt links.
LINK_ORDER="TKXDESTEP TKSTEP TKSTEP209 TKSTEPAttr TKSTEPBase TKXCAF TKXSBase TKVCAF TKCAF TKLCAF
            TKCDF TKV3d TKService TKMesh TKBO TKPrim TKHLR TKShHealing TKTopAlgo TKGeomAlgo
            TKBRep TKGeomBase TKG3d TKG2d TKMath TKernel"
LINK_ORDER="$(echo $LINK_ORDER)"

# Change this when the build options below change, so that existing builds are redone.
RECIPE=1

usage() {
    echo "usage: native/scripts/build-occt.sh host | android [abi]" >&2
    exit 1
}

log() { printf '\n==> %s\n' "$*"; }

TARGET="${1:-}"
PLATFORM_ARGS=()
case "$TARGET" in
    host)
        [ $# -le 1 ] || usage
        PREFIX="$WORK/host/occt"
        BUILD="$WORK/host/build/occt"
        NM="nm"
        SYSTEM_LIBS="-pthread -ldl"
        SYSTEM_LIBS_CMAKE="Threads::Threads \${CMAKE_DL_LIBS}"
        TARGET_KEY="host $("${CXX:-c++}" --version | sed -n 1p)"
        # separate sections let the linker drop what a program does not use (--gc-sections)
        PLATFORM_ARGS=(
            "-DCMAKE_C_FLAGS=-g0 -ffunction-sections -fdata-sections"
            "-DCMAKE_CXX_FLAGS=-g0 -ffunction-sections -fdata-sections"
        )
        ;;
    android)
        [ $# -le 2 ] || usage
        ABI="${2:-arm64-v8a}"
        API="${SLICY_ANDROID_API:-28}"
        SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
        NDK="${ANDROID_NDK_HOME:-$SDK/ndk/28.2.13676358}"
        case "$ABI" in
            arm64-v8a | x86_64) ;;
            *) echo "Unsupported ABI: $ABI (supported: arm64-v8a, x86_64)" >&2; exit 1 ;;
        esac
        TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
        if [ ! -x "$TOOLCHAIN/bin/clang" ]; then
            echo "Android NDK not found in $NDK (run scripts/setup-android-sdk.sh or set ANDROID_NDK_HOME)" >&2
            exit 1
        fi
        PREFIX="$WORK/android/$ABI/occt"
        BUILD="$WORK/android/$ABI/build/occt"
        NM="$TOOLCHAIN/bin/llvm-nm"
        # libdl is linked by the compiler driver, except into static executables
        SYSTEM_LIBS="-llog"
        SYSTEM_LIBS_CMAKE="log"
        TARGET_KEY="android $ABI api $API ndk $(sed -n 's/^Pkg.Revision *= *//p' "$NDK/source.properties")"
        # the same settings as for the other libraries of the engine (build-android-deps.sh)
        PLATFORM_ARGS=(
            "-DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake"
            "-DANDROID_ABI=$ABI"
            "-DANDROID_PLATFORM=android-$API"
            "-DANDROID_STL=c++_static"
            "-DCMAKE_C_FLAGS=-g0"
            "-DCMAKE_CXX_FLAGS=-g0"
            "-DCMAKE_POSITION_INDEPENDENT_CODE=ON"
        )
        ;;
    *) usage ;;
esac

if [ ! -f "$BBS_PATCH" ]; then
    echo "The Bambu Studio sources are missing. Run native/scripts/fetch-sources.sh first." >&2
    exit 1
fi
if ! echo "$BBS_PATCH_SHA256  $BBS_PATCH" | sha256sum -c --status; then
    echo "error: $BBS_PATCH is not the patch this script was made for." >&2
    echo "       Check what changed and adjust BBS_PATCH_SHA256 (and the build options)." >&2
    exit 1
fi
PATCHES=("$BBS_PATCH" "$ROOT"/scripts/occt/*.patch)
PATCH_KEY="$(cat "${PATCHES[@]}" | sha256sum | cut -d ' ' -f 1)"
KEY="occt $COMMIT, patches $PATCH_KEY, $TARGET_KEY, recipe $RECIPE"

how_to_use() {
    cat << EOF

OCCT 7.6.0 for $TARGET_KEY: $PREFIX
  headers     include/opencascade
  libraries   lib/libTK*.a (static, position independent)
  licence     share/doc/opencascade (LGPL 2.1 with the Open CASCADE exception)

With CMake: -DOpenCASCADE_DIR=$PREFIX/lib/cmake/opencascade, then
  find_package(OpenCASCADE REQUIRED)
  target_include_directories(<target> PUBLIC \${OpenCASCADE_INCLUDE_DIR})
  target_link_libraries(<target> $LINK_ORDER $SYSTEM_LIBS_CMAKE)
The package's targets know nothing of each other and OpenCASCADE_LIBRARIES is not sorted:
link the libraries in the order given here, each one before those it depends on.

Without CMake:
  -I$PREFIX/include/opencascade
  -L$PREFIX/lib $(printf -- '-l%s ' $LINK_ORDER)$SYSTEM_LIBS
EOF
}

if [ -f "$PREFIX/.built" ] && [ "$(cat "$PREFIX/.built")" = "$KEY" ]; then
    echo "OCCT is already built."
    how_to_use
    exit 0
fi

# ---------------------------------------------------------------------------------------
# Sources
# ---------------------------------------------------------------------------------------
if [ ! -d "$SRC/.git" ]; then
    if [ -e "$SRC" ]; then
        echo "error: $SRC exists but is not a git checkout. Remove it and run this script again." >&2
        exit 1
    fi
    log "Cloning OCCT $TAG"
    mkdir -p "$(dirname "$SRC")"
    (
        cd "$(dirname "$SRC")"
        # git takes an address for a local path if there is one of that name, as there would
        # be with a directory "https:" here
        if [ -n "$(find . -maxdepth 1 -name '*:*')" ]; then
            echo "error: $(pwd) has an entry with a colon in its name. Remove it before cloning." >&2
            exit 1
        fi
        # the large files of the repository (test data, documentation pictures) are not needed
        GIT_LFS_SKIP_SMUDGE=1 git -c advice.detachedHead=false clone -q --depth 1 --branch "$TAG" "$URL" "$(basename "$SRC")"
    )
fi
HEAD_COMMIT="$(git -C "$SRC" rev-parse HEAD)"
if [ "$HEAD_COMMIT" != "$COMMIT" ]; then
    echo "error: $SRC is at revision $HEAD_COMMIT, expected $COMMIT ($TAG)" >&2
    exit 1
fi

# The patches are applied once; which ones is remembered next to the checkout's git data.
PATCH_STAMP="$SRC/.git/slicy-patches"
if [ "$(cat "$PATCH_STAMP" 2> /dev/null)" != "$PATCH_KEY" ]; then
    if [ -n "$(git -C "$SRC" status --porcelain)" ]; then
        echo "error: $SRC has changes other than the current patches." >&2
        echo "       Remove the directory and run this script again." >&2
        exit 1
    fi
    for patch in "${PATCHES[@]}"; do
        git -C "$SRC" apply --whitespace=nowarn "$patch"
        echo "Applied: $(basename "$patch")"
    done
    echo "$PATCH_KEY" > "$PATCH_STAMP"
fi

# ---------------------------------------------------------------------------------------
# Build
# ---------------------------------------------------------------------------------------
LAUNCHER=()
if command -v ccache > /dev/null 2>&1; then
    LAUNCHER=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
fi

# a build directory made with other settings is of no use
if [ "$(cat "$BUILD/.slicy-key" 2> /dev/null)" != "$KEY" ]; then
    rm -rf "$BUILD"
fi
mkdir -p "$BUILD"
echo "$KEY" > "$BUILD/.slicy-key"

log "Configuring OCCT ($TARGET_KEY)"
# Every module is switched off; BUILD_ADDITIONAL_TOOLKITS then selects single toolkits.
# OCCT_NO_PLUGINS and -fPIC come from OCCT's own build files for static libraries.
# The package registry in the home directory is not written to: a build tree registered
# there could be picked up by a later find_package(OpenCASCADE) for the other platform.
cmake -S "$SRC" -B "$BUILD" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_LIBRARY_TYPE=Static \
    -DINSTALL_DIR="$PREFIX" \
    -DINSTALL_DIR_LAYOUT=Unix \
    -DBUILD_MODULE_FoundationClasses=OFF \
    -DBUILD_MODULE_ModelingData=OFF \
    -DBUILD_MODULE_ModelingAlgorithms=OFF \
    -DBUILD_MODULE_Visualization=OFF \
    -DBUILD_MODULE_ApplicationFramework=OFF \
    -DBUILD_MODULE_DataExchange=OFF \
    -DBUILD_MODULE_Draw=OFF \
    "-DBUILD_ADDITIONAL_TOOLKITS=$TOOLKITS" \
    -DBUILD_DOC_Overview=OFF \
    -DBUILD_SAMPLES_QT=OFF \
    -DBUILD_Inspector=OFF \
    -DUSE_XLIB=OFF \
    -DUSE_OPENGL=OFF \
    -DUSE_GLES2=OFF \
    -DUSE_FREETYPE=OFF \
    -DUSE_FREEIMAGE=OFF \
    -DUSE_FFMPEG=OFF \
    -DUSE_OPENVR=OFF \
    -DUSE_RAPIDJSON=OFF \
    -DUSE_DRACO=OFF \
    -DUSE_TBB=OFF \
    -DUSE_EIGEN=OFF \
    -DUSE_TK=OFF \
    -DUSE_VTK=OFF \
    -DCMAKE_EXPORT_NO_PACKAGE_REGISTRY=ON \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    "${PLATFORM_ARGS[@]}" \
    "${LAUNCHER[@]}" > "$BUILD.configure.log" 2>&1 || { tail -n 40 "$BUILD.configure.log"; exit 1; }

log "Building OCCT with $JOBS jobs (log: $BUILD.build.log)"
cmake --build "$BUILD" -j "$JOBS" > "$BUILD.build.log" 2>&1 || { tail -n 60 "$BUILD.build.log"; exit 1; }

log "Installing into $PREFIX"
rm -rf "$PREFIX"
cmake --install "$BUILD" > "$BUILD.install.log" 2>&1 || { tail -n 40 "$BUILD.install.log"; exit 1; }
# Bambu Studio's patch takes the licence texts out of the installation; they belong to it.
mkdir -p "$PREFIX/share/doc/opencascade"
cp "$SRC/LICENSE_LGPL_21.txt" "$SRC/OCCT_LGPL_EXCEPTION.txt" "$PREFIX/share/doc/opencascade/"

# ---------------------------------------------------------------------------------------
# Checks
# ---------------------------------------------------------------------------------------
BUILT="$(cd "$PREFIX/lib" && ls libTK*.a | sed 's/^lib//; s/\.a$//' | sort | tr '\n' ' ')"
WANTED="$(printf '%s\n' $LINK_ORDER | sort | tr '\n' ' ')"
if [ "$BUILT" != "$WANTED" ]; then
    echo "error: the libraries in $PREFIX/lib are not the ones of LINK_ORDER:" >&2
    echo "       built:    $BUILT" >&2
    echo "       expected: $WANTED" >&2
    exit 1
fi

# The engine must not refer to any network function. Nothing in these libraries may either,
# whether or not the linker would drop it: sockets, name service, interfaces, host name.
NETWORK='socket|socketpair|connect|bind|listen|accept4?|send|sendto|sendmsg|sendmmsg|recv|recvfrom|recvmsg|recvmmsg'
NETWORK="$NETWORK|getsockopt|setsockopt|getsockname|getpeername|shutdown|getaddrinfo|freeaddrinfo|getnameinfo"
NETWORK="$NETWORK|gethostby.*|getnetby.*|getservby.*|getprotoby.*|inet_.*|getifaddrs|freeifaddrs|if_.*|res_.*|dn_.*"
NETWORK="$NETWORK|gethostname|sethostname|getdomainname|setdomainname"
"$NM" -A --undefined-only "$PREFIX"/lib/libTK*.a > "$BUILD.undefined.txt" 2> "$BUILD.nm.log" \
    || { tail -n 20 "$BUILD.nm.log"; exit 1; }
if ! grep -q ' U memcpy$' "$BUILD.undefined.txt"; then
    echo "error: could not list the symbols of the libraries (see $BUILD.nm.log)" >&2
    exit 1
fi
FOUND="$(awk -v re="^($NETWORK)\$" '$NF ~ re' "$BUILD.undefined.txt")"
if [ -n "$FOUND" ]; then
    echo "error: network functions are referred to:" >&2
    echo "$FOUND" >&2
    exit 1
fi

echo "$KEY" > "$PREFIX/.built"
log "Done"
how_to_use
