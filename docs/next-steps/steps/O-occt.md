# Step O — OCCT static libraries for the PC and for Android (preparation for STEP import)

Tree: MAIN (`/home/user/Slicy`). You may add `native/scripts/build-occt.sh`, small sample
files under `native/tests/data/step/`, and things under `native/.work/` (git-ignored). **Do not
edit** `native/CMakeLists.txt`, `native/patches/`, `native/src/`, `native/scripts/build-host.sh`,
`build-android.sh`, `build-android-deps.sh`, `bundle-resources.py` — another agent is working
on the engine in the same tree right now. Wiring OCCT into the engine is a later step; you
prepare the libraries and prove that they work.

## Goal

Bambu Studio reads STEP files with Open CASCADE Technology (OCCT) 7.6.0
(`/home/user/bambulab/bambustudio/deps/OCCT/OCCT.cmake` with `0001-OCCT-fix.patch`;
`src/libslic3r/Format/STEP.cpp`; the toolkit list in `src/libslic3r/CMakeLists.txt`). Our
headless build stubs STEP out. Build the same OCCT, same patch, as **static, position
independent** libraries, only the toolkits that `STEP.cpp` needs (and their dependencies), for

1. the PC (x86_64 Linux, the compiler the host build uses), and
2. Android arm64-v8a with the NDK and settings that `native/scripts/build-android-deps.sh` uses
   (read it: NDK 28.2.13676358, API 28, static libc++, its flags and prefix layout).

## Requirements

- Source: `GIT_LFS_SKIP_SMUDGE=1 git clone --depth 1 --branch V7_6_0 https://github.com/Open-Cascade-SAS/OCCT <new empty dir under native/.work/…>`
  (before cloning, `find . -maxdepth 1 -name '*:*'` in the clone's parent must print nothing).
  Pin the commit hash in the script and verify it, the way `native/scripts/fetch-sources.sh`
  does for Bambu Studio. Apply upstream's patch from the Bambu Studio tree
  (`native/.work/src/BambuStudio/deps/OCCT/0001-OCCT-fix.patch`).
- No dependency of the result on X11, OpenGL/EGL, freetype, fontconfig, Tcl/Tk, TBB, FreeImage,
  VTK, FFmpeg, RapidJSON. Font rendering and visualisation are not needed; if a toolkit that
  STEP import drags in (TKService, TKV3d, TKVCAF via TKXCAF in 7.6) wants them, configure them
  away or patch minimally and document the patch (keep our patches as files next to the script,
  e.g. `native/patches/occt-*.patch` is **not** allowed in this step — put them in
  `native/scripts/occt/` and mention them in your report).
- Check the undefined symbols of the Android libraries: nothing beyond libc/libm/libdl/liblog
  and libc++ may remain when a STEP reader is linked. **No socket/network functions** may be
  pulled into a linked binary (check with `llvm-nm`/`readelf` on the proof binary; OCCT has
  OSD_Socket-like code — make sure it is not linked or report exactly what is).
- `native/scripts/build-occt.sh host|android` builds everything idempotently (`JOBS`, default
  2; ccache if present), installs into a prefix of its own (`native/.work/host/occt` and
  `native/.work/android/arm64-v8a/occt`, or tell why elsewhere), and prints how the engine's
  CMake should find and link it (config package or explicit library order for static linking).
- **Proof.** A tiny C++ program (in your scratch directory, not in the repository) that reads a
  STEP file the way `STEP.cpp` does (STEPCAFControl_Reader → shapes → BRepMesh_IncrementalMesh
  → triangles) and prints solids/triangle counts. Build and run it natively, and as a static
  ARM executable under `qemu-aarch64-static`, on the sample files; both must give the same
  counts. Report the size the reader adds to a stripped, `--gc-sections` linked binary.
- **Sample files.** Generate a few small STEP files with OCCT itself (STEPControl_Writer or
  STEPCAFControl_Writer): a box, a cylinder with a hole, an assembly of two named solids with
  colours, one file in inches if the unit handling of `STEP.cpp` cares. Put them into
  `native/tests/data/step/` (a few KB each, self-generated, so no licence question) with a
  short README saying how they were made.
- Use `-j2` — other builds run at the same time.

## Done means

Both prefixes exist with the static libraries and headers; the script rebuilds them from
nothing (prove at least the configure step of a clean run, and say what you did not re-run);
the proof program gives equal results on PC and ARM/qemu; the report lists library sizes, link
order, the pinned commit, patches, licence facts (OCCT is LGPL-2.1 with the Open CASCADE
exception — quote the exact licence file names in the source tree) and anything the
integration step must know.
