# Slicy native engine.
#
# Builds the slicing core of Bambu Studio (libslic3r, AGPL-3.0) without any desktop GUI
# parts, plus the small C++ layer ("slicy_core") that the Android app talks to.
#
# The same project builds
#   * for Android (through the NDK toolchain, used by Gradle): libslicy.so with the JNI bridge
#   * for the host (Linux): the `slicy_cli` test tool, used to verify slicing on a PC
#
# Expected layout (created by native/scripts/fetch-sources.sh and build-occt.sh):
#   SLICY_BBS_DIR  -> patched Bambu Studio checkout
#   SLICY_OCCT_DIR -> checked static OCCT installation for the target platform
# Other libraries are found through CMAKE_PREFIX_PATH / CMAKE_FIND_ROOT_PATH.
cmake_minimum_required(VERSION 3.22)
project(slicy_native LANGUAGES C CXX)

set(SLICY_BBS_DIR "${CMAKE_CURRENT_LIST_DIR}/.work/src/BambuStudio" CACHE PATH "Patched Bambu Studio source tree")
set(SLICY_OCCT_DIR "" CACHE PATH "OCCT prefix from native/scripts/build-occt.sh")
option(SLICY_BUILD_CLI "Build the slicy_cli command line test tool" ON)
option(SLICY_BUILD_JNI "Build the JNI bridge (libslicy.so)" ${ANDROID})

if (NOT EXISTS "${SLICY_BBS_DIR}/src/libslic3r/CMakeLists.txt")
    message(FATAL_ERROR "Bambu Studio sources not found in ${SLICY_BBS_DIR}. Run native/scripts/fetch-sources.sh first.")
endif ()

if (NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
endif ()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

# ---------------------------------------------------------------------------------------
# Settings that the Bambu Studio top level CMakeLists.txt normally provides
# ---------------------------------------------------------------------------------------
set(LIBDIR "${SLICY_BBS_DIR}/src")
set(LIBDIR_BIN "${CMAKE_CURRENT_BINARY_DIR}/bbs")
set(SLIC3R_RESOURCES_DIR "${SLICY_BBS_DIR}/resources")
list(APPEND CMAKE_MODULE_PATH "${SLICY_BBS_DIR}/cmake/modules")

set(BBL_RELEASE_TO_PUBLIC "1")
set(BBL_INTERNAL_TESTING "0")
include("${SLICY_BBS_DIR}/version.inc")

set(SLICY_HEADLESS ON)
set(SLIC3R_STATIC ON)
set(SLIC3R_GUI OFF)
set(SLIC3R_PROFILE OFF)
set(SLIC3R_HAS_OPENMESHCRAFT_BOOLEAN FALSE CACHE INTERNAL "" FORCE)
option(SLIC3R_PCH "Use precompiled headers" ON)
set(IS_CROSS_COMPILE ${CMAKE_CROSSCOMPILING})

add_compile_options(-fsigned-char)
add_compile_options(-Wno-reorder -Wno-unused-function -Wno-unused-variable -Wno-unused-but-set-variable
                    -Wno-unused-label -Wno-unused-local-typedefs -Wno-ignored-attributes
                    -Wno-deprecated-declarations -Wno-unknown-pragmas -Wno-sign-compare)
add_compile_options(-Werror=return-type)
if (CMAKE_CXX_COMPILER_ID MATCHES "Clang")
    include(CheckCXXCompilerFlag)
    check_cxx_compiler_flag("-Wno-error=enum-constexpr-conversion" HAVE_FLAG_ENUM_CONSTEXPR_CONVERSION)
    if (HAVE_FLAG_ENUM_CONSTEXPR_CONVERSION)
        add_compile_options(-Wno-error=enum-constexpr-conversion)
    endif ()
    add_compile_options(-Wno-unknown-warning-option -Wno-overloaded-virtual -Wno-inconsistent-missing-override)
elseif (CMAKE_CXX_COMPILER_ID STREQUAL "GNU")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -fext-numeric-literals")
endif ()

add_definitions(-DSLICY_HEADLESS)
# Boost.Log is linked statically; Boost.Bind placeholders are used unqualified all over libslic3r.
add_definitions(-DBOOST_BIND_GLOBAL_PLACEHOLDERS -DBOOST_ALLOW_DEPRECATED_HEADERS)

include_directories("${LIBDIR}")
include_directories("${LIBDIR}/libigl")
include_directories(BEFORE SYSTEM "${LIBDIR}/eigen")
include_directories("${CMAKE_CURRENT_LIST_DIR}/src/compat")

# ---------------------------------------------------------------------------------------
# Third party libraries
# ---------------------------------------------------------------------------------------
set(Boost_USE_STATIC_LIBS ${SLICY_STATIC_DEPS})
set(_boost_components system filesystem thread log locale regex chrono atomic date_time iostreams)
find_package(Boost 1.83 REQUIRED COMPONENTS ${_boost_components})
add_library(boost_headeronly INTERFACE)
target_link_libraries(boost_headeronly INTERFACE Boost::boost)
add_library(boost_libs INTERFACE)
target_link_libraries(boost_libs INTERFACE boost_headeronly)
foreach (_comp ${_boost_components})
    target_link_libraries(boost_libs INTERFACE Boost::${_comp})
endforeach ()
if (NOT Boost_USE_STATIC_LIBS)
    target_compile_definitions(boost_headeronly INTERFACE BOOST_LOG_DYN_LINK)
endif ()

find_package(Threads REQUIRED)
find_package(TBB REQUIRED)
find_package(ZLIB REQUIRED)
find_package(PNG REQUIRED)
find_package(EXPAT REQUIRED)
find_package(cereal REQUIRED)
if (NOT TARGET cereal)
    # newer cereal packages only export cereal::cereal
    add_library(cereal INTERFACE)
    target_link_libraries(cereal INTERFACE cereal::cereal)
endif ()
find_package(NLopt 1.4 REQUIRED)

# Use only the static archives checked by build-occt.sh, in Bambu Studio's link order.
# The OCCT package otherwise adds definitions to every target in this directory.
if (NOT EXISTS "${SLICY_OCCT_DIR}/.built")
    message(FATAL_ERROR "Missing OCCT installation. Use native/scripts/build-host.sh or build-android.sh.")
endif ()
add_library(slicy_occt INTERFACE)
foreach (_toolkit TKXDESTEP TKSTEP TKSTEP209 TKSTEPAttr TKSTEPBase TKXCAF TKXSBase TKVCAF
                  TKCAF TKLCAF TKCDF TKV3d TKService TKMesh TKBO TKPrim TKHLR TKShHealing
                  TKTopAlgo TKGeomAlgo TKBRep TKGeomBase TKG3d TKG2d TKMath TKernel)
    target_link_libraries(slicy_occt INTERFACE "${SLICY_OCCT_DIR}/lib/lib${_toolkit}.a")
endforeach ()
target_link_libraries(slicy_occt INTERFACE Threads::Threads ${CMAKE_DL_LIBS})

# libnoise (fuzzy skin noise patterns)
find_path(SLICY_NOISE_INCLUDE_DIR NAMES noise.h PATH_SUFFIXES libnoise noise REQUIRED)
find_library(SLICY_NOISE_LIBRARY NAMES noise_static libnoise_static noise REQUIRED)
add_library(noise::noise UNKNOWN IMPORTED GLOBAL)
set_target_properties(noise::noise PROPERTIES
    IMPORTED_LOCATION "${SLICY_NOISE_LIBRARY}"
    INTERFACE_INCLUDE_DIRECTORIES "${SLICY_NOISE_INCLUDE_DIR}")

# Source encoding checks are a desktop developer aid; not needed here.
function(encoding_check TARGET)
endfunction()

# ---------------------------------------------------------------------------------------
# Bambu Studio libraries
# ---------------------------------------------------------------------------------------
set(MCUT_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(MCUT_BUILD_TUTORIALS OFF CACHE BOOL "" FORCE)
set(MCUT_BUILD_DOCUMENTATION OFF CACHE BOOL "" FORCE)
set(CLIPPER2_UTILS OFF CACHE BOOL "" FORCE)
set(CLIPPER2_EXAMPLES OFF CACHE BOOL "" FORCE)
set(CLIPPER2_TESTS OFF CACHE BOOL "" FORCE)

foreach (_lib admesh boost clipper clipper2 miniz glu-libtess qhull semver libigl mcut libnest2d libslic3r)
    add_subdirectory("${LIBDIR}/${_lib}" "bbs/${_lib}" EXCLUDE_FROM_ALL)
endforeach ()

# ---------------------------------------------------------------------------------------
# Pieces that libslic3r expects from parts of Bambu Studio (or from libraries) that are not
# built here. libslic3r refers to them, so they are linked into it.
# ---------------------------------------------------------------------------------------
add_library(slicy_support STATIC
    src/compat/openssl/md5.h
    src/compat/md5.c
    src/compat/nanosvg_impl.cpp
    src/compat/headless_stubs.cpp
    # colour space helpers used by the flush volume calculation live in the GUI tree
    "${LIBDIR}/slic3r/Utils/ColorSpaceConvert.cpp"
)
target_link_libraries(slicy_support PRIVATE boost_headeronly)
target_link_libraries(libslic3r slicy_support slicy_occt)

# ---------------------------------------------------------------------------------------
# Slicy core
# ---------------------------------------------------------------------------------------
add_library(slicy_core STATIC
    src/core/slicy_core.hpp
    src/core/engine_impl.hpp
    src/core/engine_export.cpp
    src/core/engine_gcode.cpp
    src/core/engine_plates.cpp
    src/core/engine_presets.cpp
    src/core/engine_scene.cpp
    src/core/engine_slice.cpp
    src/core/logging.cpp
    src/core/logging.hpp
    src/core/step.cpp
    src/core/step_result.cpp
    src/core/thumbnail.cpp
    src/core/thumbnail.hpp
    src/core/translations.cpp
    src/core/translations.hpp
)
target_include_directories(slicy_core PUBLIC src/core)
target_link_libraries(slicy_core PUBLIC libslic3r libslic3r_cgal libnest2d)
# painting
target_sources(slicy_core PRIVATE src/core/engine_paint.cpp)

# Model.hpp includes STEP.hpp throughout the engine. Only the reader and its callers
# need the full Step class and OCCT headers. Match the OCCT inline function definitions.
set_source_files_properties(
    "${LIBDIR}/libslic3r/Model.cpp" "${LIBDIR}/libslic3r/Format/STEP.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/core/step.cpp"
    TARGET_DIRECTORY libslic3r slicy_core
    PROPERTIES COMPILE_DEFINITIONS "SLICY_STEP_READER;OCC_CONVERT_SIGNALS"
               INCLUDE_DIRECTORIES "${SLICY_OCCT_DIR}/include/opencascade")

if (SLICY_BUILD_CLI)
    add_executable(slicy_cli src/cli/main.cpp)
    target_link_libraries(slicy_cli PRIVATE slicy_core)
    target_link_options(slicy_cli PRIVATE -Wl,--gc-sections)
    # test hooks (project export for the painting tests)
    target_sources(slicy_cli PRIVATE src/cli/engine_testing.cpp src/cli/engine_testing.hpp)
    if (ANDROID)
        # A static executable needs no Android system around it, so the engine as built for
        # Android can be tested on a PC with a user mode emulator (qemu-aarch64-static).
        target_sources(slicy_cli PRIVATE src/cli/android_log_stub.c)
        target_link_options(slicy_cli PRIVATE -static)
    endif ()
endif ()

if (SLICY_BUILD_JNI)
    add_library(slicy SHARED src/jni/slicy_jni.cpp)
    if (ANDROID)
        # engine log messages go to logcat
        target_link_libraries(slicy PRIVATE slicy_core log)
    else ()
        # Host build of the bridge: lets the tests of the "engine" Gradle module run the real
        # engine in a desktop Java VM.
        find_path(SLICY_JNI_INCLUDE_DIR jni.h HINTS "$ENV{JAVA_HOME}/include" /usr/lib/jvm/default-java/include REQUIRED)
        target_include_directories(slicy PRIVATE "${SLICY_JNI_INCLUDE_DIR}" "${SLICY_JNI_INCLUDE_DIR}/linux")
        target_link_libraries(slicy PRIVATE slicy_core)
    endif ()
    target_link_options(slicy PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
endif ()
