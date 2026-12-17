#!/usr/bin/env bash
# Cross-compiles the third party libraries needed by the slicing engine for Android.
#
#   native/scripts/fetch-sources.sh
#   native/scripts/build-android-deps.sh [abi]        (default abi: arm64-v8a)
#   native/scripts/build-android.sh [abi]             (also builds OCCT for STEP)
#
# Everything is downloaded from the projects' official locations, checked against the
# pinned checksums / commits below, and installed as static libraries into
#   native/.work/android/<abi>/prefix
# OCCT has its own checked prefix next to this one, managed by build-occt.sh.
#
# Environment:
#   SLICY_WORK_DIR                    sources and dependencies (default native/.work)
#   ANDROID_HOME / ANDROID_NDK_HOME   Android SDK / NDK location
#   SLICY_ANDROID_API                 minimum Android API level (default 28)
#   JOBS                              parallel build jobs (default: number of CPUs)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${SLICY_WORK_DIR:-$ROOT/.work}"
case "$WORK" in /*) ;; *) WORK="$PWD/$WORK" ;; esac
ABI="${1:-arm64-v8a}"
API="${SLICY_ANDROID_API:-28}"
JOBS="${JOBS:-$(nproc)}"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/28.2.13676358}"

case "$ABI" in
    arm64-v8a) TRIPLE=aarch64-linux-android ;;
    x86_64)    TRIPLE=x86_64-linux-android ;;
    *) echo "Unsupported ABI: $ABI (supported: arm64-v8a, x86_64)" >&2; exit 1 ;;
esac

TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
if [ ! -x "$TOOLCHAIN/bin/clang" ]; then
    echo "Android NDK not found in $NDK (run scripts/setup-android-sdk.sh or set ANDROID_NDK_HOME)" >&2
    exit 1
fi

DL="$WORK/dl"
SRC="$WORK/android/src"
BUILD="$WORK/android/$ABI/build"
PREFIX="$WORK/android/$ABI/prefix"
STAMPS="$PREFIX/.stamps"
mkdir -p "$DL/git" "$SRC" "$BUILD" "$PREFIX/include" "$PREFIX/lib" "$STAMPS"

log() { printf '\n==> %s\n' "$*"; }

# fetch_file <file name> <sha256> <url>
fetch_file() {
    local name="$1" sha="$2" url="$3"
    if [ ! -f "$DL/$name" ] || ! echo "$sha  $DL/$name" | sha256sum -c --status; then
        log "Downloading $name"
        curl -fL --retry 4 --retry-delay 2 -o "$DL/$name.part" "$url"
        mv "$DL/$name.part" "$DL/$name"
    fi
    echo "$sha  $DL/$name" | sha256sum -c --status || { echo "Checksum mismatch: $name" >&2; exit 1; }
}

# fetch_git <directory name> <tag> <commit> <url>
fetch_git() {
    local name="$1" tag="$2" commit="$3" url="$4"
    if [ ! -d "$DL/git/$name/.git" ]; then
        log "Cloning $name $tag"
        rm -rf "$DL/git/$name"
        GIT_LFS_SKIP_SMUDGE=1 git clone -q --depth 1 --branch "$tag" "$url" "$DL/git/$name"
    fi
    local have
    have="$(git -C "$DL/git/$name" rev-parse HEAD)"
    [ "$have" = "$commit" ] || { echo "Unexpected commit for $name: $have (expected $commit)" >&2; exit 1; }
}

# unpack <archive> <directory name>: extracts into $SRC/<directory name>, dropping the top level folder
unpack() {
    local archive="$1" dir="$2"
    [ -f "$SRC/$dir/.unpacked" ] && return 0
    log "Unpacking $archive"
    rm -rf "$SRC/$dir"
    mkdir -p "$SRC/$dir"
    tar -xf "$DL/$archive" -C "$SRC/$dir" --strip-components=1
    touch "$SRC/$dir/.unpacked"
}

done_already() { [ -f "$STAMPS/$1" ]; }
mark_done() { touch "$STAMPS/$1"; }

# cmake_install <name> <source dir> [cmake args...]
cmake_install() {
    local name="$1" src="$2"
    shift 2
    log "Building $name"
    rm -rf "$BUILD/$name"
    cmake -S "$src" -B "$BUILD/$name" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$ABI" \
        -DANDROID_PLATFORM="android-$API" \
        -DANDROID_STL=c++_static \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_C_FLAGS=-g0 \
        -DCMAKE_CXX_FLAGS=-g0 \
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        -DBUILD_SHARED_LIBS=OFF \
        -DCMAKE_INSTALL_PREFIX="$PREFIX" \
        -DCMAKE_INSTALL_LIBDIR=lib \
        -DCMAKE_FIND_ROOT_PATH="$PREFIX" \
        -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
        "$@" > "$BUILD/$name.configure.log" 2>&1 || { tail -n 40 "$BUILD/$name.configure.log"; exit 1; }
    cmake --build "$BUILD/$name" -j "$JOBS" > "$BUILD/$name.build.log" 2>&1 || { tail -n 60 "$BUILD/$name.build.log"; exit 1; }
    cmake --install "$BUILD/$name" > "$BUILD/$name.install.log" 2>&1 || { tail -n 40 "$BUILD/$name.install.log"; exit 1; }
}

# autotools_install <name> <source dir> [configure args...]   (builds in a copy of the sources)
autotools_install() {
    local name="$1" src="$2"
    shift 2
    log "Building $name"
    rm -rf "$BUILD/$name"
    mkdir -p "$BUILD/$name"
    (
        cd "$BUILD/$name"
        export CC="$TOOLCHAIN/bin/${TRIPLE}${API}-clang"
        export CXX="$TOOLCHAIN/bin/${TRIPLE}${API}-clang++"
        export AR="$TOOLCHAIN/bin/llvm-ar"
        export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
        export NM="$TOOLCHAIN/bin/llvm-nm"
        export STRIP="$TOOLCHAIN/bin/llvm-strip"
        export CFLAGS="-O2 -fPIC -g0"
        export CXXFLAGS="-O2 -fPIC -g0"
        "$src/configure" --host="$TRIPLE" --build="$(gcc -dumpmachine 2>/dev/null || echo x86_64-pc-linux-gnu)" \
            --prefix="$PREFIX" --disable-shared --enable-static --with-pic "$@" > configure.out 2>&1 \
            || { tail -n 40 configure.out; exit 1; }
        make -j "$JOBS" > make.out 2>&1 || { tail -n 60 make.out; exit 1; }
        make install > install.out 2>&1 || { tail -n 40 install.out; exit 1; }
    )
}

# ---------------------------------------------------------------------------------------
# Sources
# ---------------------------------------------------------------------------------------
fetch_file boost-1.84.0.tar.gz 4d27e9efed0f6f152dc28db6430b9d3dfb40c0345da7342eaa5a987dde57bd95 \
    https://github.com/boostorg/boost/releases/download/boost-1.84.0/boost-1.84.0.tar.gz
fetch_file gmp-6.3.0.tar.xz a3c2b80201b89e68616f4ad30bc66aee4927c3ce50e33929ca819d5c43538898 \
    https://gmplib.org/download/gmp/gmp-6.3.0.tar.xz
fetch_file mpfr-4.2.1.tar.xz 277807353a6726978996945af13e52829e3abd7a9a5b7fb2793894e18f1fcbb2 \
    http://archive.ubuntu.com/ubuntu/pool/main/m/mpfr4/mpfr4_4.2.1.orig.tar.xz
fetch_file CGAL-5.6.2.tar.xz 458f60df8e8f1f2fdad93c8f24e1aa8f4b095cc61a14fac81b90680d7306a42e \
    https://github.com/CGAL/cgal/releases/download/v5.6.2/CGAL-5.6.2.tar.xz
fetch_file expat-2.7.1.tar.xz 354552544b8f99012e5062f7d570ec77f14b412a3ff5c7d8d0dae62c0d217c30 \
    https://github.com/libexpat/libexpat/releases/download/R_2_7_1/expat-2.7.1.tar.xz
fetch_git oneTBB   v2021.13.0 1c4c93fc5398c4a1acb3492c02db4699f3048dea https://github.com/uxlfoundation/oneTBB.git
fetch_git nlopt    v2.7.1     09b3c2a6da71cabcb98d2c8facc6b83d2321ed71 https://github.com/stevengj/nlopt.git
fetch_git libpng   v1.6.43    ed217e3e601d8e462f7fd1e04bed43ac42212429 https://github.com/pnggroup/libpng.git
fetch_git cereal   v1.3.2     ebef1e929807629befafbb2918ea1a08c7194554 https://github.com/USCiLab/cereal.git
fetch_git libnoise v1.0.0     7e7c98c06a67d5203dd780b45e9a25d3ec930fd8 https://github.com/bambulab/libnoise.git

# ---------------------------------------------------------------------------------------
# Builds
# ---------------------------------------------------------------------------------------
if ! done_already gmp; then
    unpack gmp-6.3.0.tar.xz gmp
    # the C++ interface (gmpxx.h) is used by libigl's CGAL helpers
    autotools_install gmp "$SRC/gmp" --enable-cxx
    mark_done gmp
fi

if ! done_already mpfr; then
    unpack mpfr-4.2.1.tar.xz mpfr
    autotools_install mpfr "$SRC/mpfr" --with-gmp="$PREFIX"
    mark_done mpfr
fi

if ! done_already expat; then
    unpack expat-2.7.1.tar.xz expat
    cmake_install expat "$SRC/expat" \
        -DEXPAT_BUILD_TOOLS=OFF -DEXPAT_BUILD_EXAMPLES=OFF -DEXPAT_BUILD_TESTS=OFF \
        -DEXPAT_BUILD_DOCS=OFF -DEXPAT_BUILD_PKGCONFIG=OFF -DEXPAT_SHARED_LIBS=OFF
    mark_done expat
fi

if ! done_already libpng; then
    cmake_install libpng "$DL/git/libpng" \
        -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF -DPNG_EXECUTABLES=OFF
    mark_done libpng
fi

if ! done_already cereal; then
    cmake_install cereal "$DL/git/cereal" \
        -DJUST_INSTALL_CEREAL=ON -DSKIP_PERFORMANCE_COMPARISON=ON -DBUILD_TESTS=OFF
    mark_done cereal
fi

if ! done_already libnoise; then
    cmake_install libnoise "$DL/git/libnoise"
    # the project only installs its top level headers; the rest is needed as well
    mkdir -p "$PREFIX/include/libnoise"
    (cd "$DL/git/libnoise/src" && find . -name '*.h' -not -path './win32/*' -print0 \
        | tar -cf - --null -T -) | tar -xf - -C "$PREFIX/include/libnoise"
    mark_done libnoise
fi

if ! done_already nlopt; then
    cmake_install nlopt "$DL/git/nlopt" \
        -DNLOPT_PYTHON=OFF -DNLOPT_OCTAVE=OFF -DNLOPT_MATLAB=OFF -DNLOPT_GUILE=OFF \
        -DNLOPT_SWIG=OFF -DNLOPT_TESTS=OFF
    mark_done nlopt
fi

if ! done_already tbb; then
    cmake_install tbb "$DL/git/oneTBB" \
        -DTBB_TEST=OFF -DTBB_STRICT=OFF -DTBB_EXAMPLES=OFF -DTBB_ENABLE_IPO=OFF \
        -DTBBMALLOC_PROXY_BUILD=OFF -DTBB_DISABLE_HWLOC_AUTOMATIC_SEARCH=ON
    mark_done tbb
fi

if ! done_already boost; then
    unpack boost-1.84.0.tar.gz boost
    cmake_install boost "$SRC/boost" \
        "-DBOOST_INCLUDE_LIBRARIES=system;filesystem;thread;log;locale;regex;chrono;atomic;date_time;iostreams" \
        -DBOOST_INSTALL_LAYOUT=system \
        -DBUILD_TESTING=OFF \
        -DBOOST_ENABLE_MPI=OFF -DBOOST_ENABLE_PYTHON=OFF \
        -DBOOST_LOCALE_ENABLE_ICU=OFF -DBOOST_LOCALE_ENABLE_ICONV=ON \
        -DBOOST_LOCALE_ENABLE_POSIX=OFF -DBOOST_LOCALE_ENABLE_STD=ON \
        -DBOOST_IOSTREAMS_ENABLE_ZLIB=ON -DBOOST_IOSTREAMS_ENABLE_BZIP2=OFF \
        -DBOOST_IOSTREAMS_ENABLE_LZMA=OFF -DBOOST_IOSTREAMS_ENABLE_ZSTD=OFF
    # The install step only covers the libraries above and what they depend on.
    # The engine uses many more header-only Boost libraries, so install all headers.
    log "Installing all Boost headers"
    for inc in "$SRC"/boost/libs/*/include/boost "$SRC"/boost/libs/numeric/*/include/boost; do
        [ -d "$inc" ] && cp -a "$inc/." "$PREFIX/include/boost/"
    done
    mark_done boost
fi

if ! done_already cgal; then
    unpack CGAL-5.6.2.tar.xz cgal
    cmake_install cgal "$SRC/cgal" -DCGAL_INSTALL_CMAKE_DIR=lib/cmake/CGAL -DWITH_CGAL_Qt5=OFF
    mark_done cgal
fi

log "Done. Libraries installed in $PREFIX"
