#!/usr/bin/env bash
# Builds Open CASCADE Technology (OCCT) 7.6.0, the CAD kernel that Bambu Studio's STEP
# import (libslic3r/Format/STEP.cpp) is written against, as static libraries:
#
#   native/scripts/build-occt.sh host             for the PC (Linux)
#   native/scripts/build-occt.sh android [abi]    for Android (default abi: arm64-v8a)
#
# Only the toolkits the STEP import needs are built, and nothing of what OCCT can use
# besides (X11, OpenGL, FreeType, fontconfig, Tcl/Tk, TBB, FreeImage, VTK, FFmpeg,
# RapidJSON ...): the libraries depend on the C and C++ runtime only (with libdl), on Android
# also on liblog.
#
# The sources are cloned from the official repository, checked against the pinned commit and
# patched with
#   * the patch Bambu Studio applies to its OCCT (deps/OCCT/0001-OCCT-fix.patch of its source
#     tree, so native/scripts/fetch-sources.sh has to be run before), and
#   * the patches in native/scripts/occt/ (README.md there says what they do and why).
#
# A build is checked before it is installed (native/scripts/occt/check-symbols.sh): no object
# file may refer to a network function. On Android, external C symbols must be listed in
# native/scripts/occt/android-imports.txt and mangled C++ imports must demangle to allowed
# standard library or runtime names. A build that fails a check is not installed.
#
# Results:
#   native/.work/src/OCCT              the patched sources (about 350 MB)
#   native/.work/host/occt             headers, libraries, CMake package for the PC
#   native/.work/android/<abi>/occt    the same for Android
# Each of the two takes about 210 MB, its build directory (build/occt beside it) 400 MB.
# A first build takes about 20 minutes with two jobs. A finished build is recognised and not
# repeated; the script then only prints how to use it. Runs for the PC and for Android may go
# on at the same time; a run waits for another one that builds for the same platform.
#
# Environment:
#   JOBS                              parallel compile jobs (default 2); about 4100 files
#   OCCT_URL                          clone from another location, e.g. a local mirror
#                                     (a directory has to be given with its absolute path)
#   CC / CXX                          C / C++ compiler for the PC (default cc / c++)
#   ANDROID_HOME / ANDROID_NDK_HOME   Android SDK / NDK location (android)
#   SLICY_ANDROID_API                 minimum Android API level (android, default 28)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${SLICY_WORK_DIR:-$ROOT/.work}"
case "$WORK" in /*) ;; *) WORK="$PWD/$WORK" ;; esac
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
        AR="ar"
        TEST_CC=("${CC:-cc}")
        # The C library of a PC differs from one distribution to the next: no list of imports,
        # only the check for network functions.
        IMPORTS="-"
        SYSTEM_LIBS="-pthread -ldl"
        SYSTEM_LIBS_CMAKE="Threads::Threads \${CMAKE_DL_LIBS}"
        STATIC_NOTE=""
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
            arm64-v8a) TRIPLE="aarch64-linux-android" ;;
            x86_64) TRIPLE="x86_64-linux-android" ;;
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
        AR="$TOOLCHAIN/bin/llvm-ar"
        TEST_CC=("$TOOLCHAIN/bin/clang" "--target=$TRIPLE$API")
        IMPORTS="$ROOT/scripts/occt/android-imports.txt"
        SYSTEM_LIBS="-llog -ldl"
        SYSTEM_LIBS_CMAKE="log \${CMAKE_DL_LIBS}"
        STATIC_NOTE="A static executable (-static, as slicy_cli is linked) cannot have log: the NDK has no
static liblog. Leave it out, keep dl, and give the program a stand-in for __android_log_write
(the engine has one: native/src/cli/android_log_stub.c)."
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
shopt -s nullglob
PATCHES=("$BBS_PATCH" "$ROOT"/scripts/occt/*.patch)
shopt -u nullglob
PATCH_KEY="$(cat "${PATCHES[@]}" | sha256sum | cut -d ' ' -f 1)"
BUILD_KEY="occt $COMMIT, patches $PATCH_KEY, $TARGET_KEY, recipe $RECIPE"
# a change of the checks has an installed build checked again
CHECKS=("$ROOT/scripts/occt/check-symbols.sh" "$ROOT/scripts/occt/test-check-symbols.sh")
[ "$IMPORTS" = "-" ] || CHECKS+=("$IMPORTS")
KEY="$BUILD_KEY, checks $(cat "${CHECKS[@]}" | sha256sum | cut -d ' ' -f 1)"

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
OCCT was compiled with OCC_CONVERT_SIGNALS defined, which changes inline code in its headers;
find_package() defines it for the targets of the calling directory, in Release builds only.

Without CMake:
  -I$PREFIX/include/opencascade -DOCC_CONVERT_SIGNALS
  -L$PREFIX/lib $(printf -- '-l%s ' $LINK_ORDER)$SYSTEM_LIBS
EOF
    if [ -n "$STATIC_NOTE" ]; then
        printf '%s\n' "$STATIC_NOTE"
    fi
}

is_built() { [ -f "$PREFIX/.built" ] && [ "$(cat "$PREFIX/.built")" = "$KEY" ]; }
if is_built; then
    echo "OCCT is already built."
    how_to_use
    exit 0
fi

# Runs for one platform share its build directory and installation, runs for all platforms
# the sources: only one at a time may use the former or prepare the latter.
wait_for() { # <file descriptor of a lock file> <what for>
    if command -v flock > /dev/null 2>&1 && ! flock -n "$1"; then
        echo "Waiting for another run of this script ($2) ..."
        flock "$1"
    fi
}
mkdir -p "$(dirname "$BUILD")" "$WORK/src"
exec 9> "$BUILD.lock"
wait_for 9 "$TARGET_KEY"
if is_built; then
    echo "OCCT is already built."
    how_to_use
    exit 0
fi

# ---------------------------------------------------------------------------------------
# Sources
# ---------------------------------------------------------------------------------------
exec 8> "$WORK/src/OCCT.lock"
wait_for 8 "the OCCT sources"
if [ ! -d "$SRC/.git" ]; then
    if [ -e "$SRC" ]; then
        echo "error: $SRC exists but is not a git checkout. Remove it and run this script again." >&2
        exit 1
    fi
    log "Cloning OCCT $TAG"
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

# What the checkout looks like: the files that differ from the commit, and their contents.
tree_state() {
    local entry
    git -C "$SRC" status --porcelain=v1 -z --untracked-files=all --no-renames \
        | while IFS= read -r -d '' entry; do
            printf '%s\n' "$entry"
            if [ -f "$SRC/${entry:3}" ]; then sha256sum < "$SRC/${entry:3}"; fi
        done | sha256sum | cut -d ' ' -f 1
}

# The patches are applied once. Which ones, and what the checkout looked like afterwards, is
# kept next to its git data; a checkout that no longer looks like that is not built from.
PATCH_STAMP="$SRC/.git/slicy-patches"
if [ "$(sed -n 1p "$PATCH_STAMP" 2> /dev/null)" != "$PATCH_KEY" ]; then
    if [ -n "$(git -C "$SRC" status --porcelain)" ]; then
        echo "error: $SRC has changes other than the current patches (were the patches" >&2
        echo "       changed?). Remove the directory and run this script again (once no other" >&2
        echo "       run of this script builds from it)." >&2
        exit 1
    fi
    for patch in "${PATCHES[@]}"; do
        git -C "$SRC" apply --whitespace=nowarn "$patch"
        echo "Applied: $(basename "$patch")"
    done
    printf '%s\n%s\n' "$PATCH_KEY" "$(tree_state)" > "$PATCH_STAMP"
elif [ "$(sed -n 2p "$PATCH_STAMP")" != "$(tree_state)" ]; then
    echo "error: $SRC is not as the patches left it: a patch was undone, or files were" >&2
    echo "       changed or added. Remove the directory and run this script again (once no" >&2
    echo "       other run of this script builds from it)." >&2
    exit 1
fi
exec 8>&-

# ---------------------------------------------------------------------------------------
# Build
# ---------------------------------------------------------------------------------------
LAUNCHER=()
if command -v ccache > /dev/null 2>&1; then
    LAUNCHER=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
fi

# a build directory made with other settings is of no use
if [ "$(cat "$BUILD/.slicy-key" 2> /dev/null)" != "$BUILD_KEY" ]; then
    rm -rf "$BUILD"
fi
mkdir -p "$BUILD"
echo "$BUILD_KEY" > "$BUILD/.slicy-key"

log "Configuring OCCT ($TARGET_KEY)"
# Every module is switched off; BUILD_ADDITIONAL_TOOLKITS then selects single toolkits.
# OCCT_NO_PLUGINS and -fPIC come from OCCT's own build files for static libraries.
# The package registry in the home directory is not written to: a build tree registered
# there could be picked up by a later find_package(OpenCASCADE) for the other platform.
# BUILD_RELEASE_DISABLE_EXCEPTIONS stays at its default, ON, as in Bambu Studio's build: the
# range checks of OCCT's classes are compiled out (No_Exception); occt/README.md says more.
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

# ---------------------------------------------------------------------------------------
# Checks, on the libraries in the build directory: a build that fails them is not installed
# ---------------------------------------------------------------------------------------
log "Checking the libraries"
LIBS="$BUILD/lib/occt" # where Bambu Studio's patch has the build put them
not_installed() {
    echo "Nothing was installed; $PREFIX was left as it was." >&2
    exit 1
}
# the toolkits of the libraries in a directory, sorted, on one line
lib_names() { { ls "$1" 2> /dev/null || true; } | sed -n 's/^lib\(TK.*\)\.a$/\1/p' | sort | tr '\n' ' '; }
BUILT="$(lib_names "$LIBS")"
WANTED="$(printf '%s\n' $LINK_ORDER | sort | tr '\n' ' ')"
if [ "$BUILT" != "$WANTED" ]; then
    echo "error: the libraries built are not the ones of LINK_ORDER:" >&2
    echo "       built:    $BUILT" >&2
    echo "       expected: $WANTED" >&2
    not_installed
fi
# The engine must not refer to any network function, so nothing in these libraries may either,
# whether or not the linker would drop it. The check is tried on planted objects first.
if ! "$ROOT/scripts/occt/test-check-symbols.sh" "$NM" "$AR" "${TEST_CC[@]}" > "$BUILD.check-test.log" 2>&1; then
    cat "$BUILD.check-test.log" >&2
    echo "error: the check of the libraries does not work with this toolchain" >&2
    not_installed
fi
"$ROOT/scripts/occt/check-symbols.sh" "$NM" "$BUILD" "$IMPORTS" "$LIBS"/libTK*.a || not_installed
echo "No network functions; $(wc -l < "$BUILD.imports.txt") names needed from outside ($BUILD.imports.txt)."

# ---------------------------------------------------------------------------------------
# Installation
# ---------------------------------------------------------------------------------------
# OCCT's installation writes part of the CMake package by absolute path, so it cannot be put
# together elsewhere first (DESTDIR) and moved. It goes straight into the prefix; a prefix
# that does not end up with exactly the checked libraries is removed.
log "Installing into $PREFIX"
failed_install() {
    rm -rf "$PREFIX"
    echo "error: the installation failed and was removed ($1)" >&2
    exit 1
}
rm -rf "$PREFIX"
cmake --install "$BUILD" > "$BUILD.install.log" 2>&1 || { tail -n 40 "$BUILD.install.log"; failed_install "$BUILD.install.log"; }
# Bambu Studio's patch takes the licence texts out of the installation; they belong to it.
mkdir -p "$PREFIX/share/doc/opencascade" \
    && cp "$SRC/LICENSE_LGPL_21.txt" "$SRC/OCCT_LGPL_EXCEPTION.txt" "$PREFIX/share/doc/opencascade/" \
    || failed_install "the licence texts could not be copied"
[ "$(lib_names "$PREFIX/lib")" = "$BUILT" ] || failed_install "other libraries than the ones built"
for lib in "$LIBS"/libTK*.a; do
    cmp -s "$lib" "$PREFIX/lib/${lib##*/}" || failed_install "${lib##*/} is not the library checked"
done
echo "$KEY" > "$PREFIX/.built"
log "Done"
how_to_use
