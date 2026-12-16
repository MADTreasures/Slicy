# Step E4 — STEP files in the engine

Tree: MAIN (`/home/user/Slicy`). You may change `native/`, `engine/`, the build product
`app/src/main/jniLibs/`, and `THIRD_PARTY_NOTICES.md` (only the OCCT entries). Nothing else in
`app/`. Steps E1, E2a, E2b and O (OCCT static libraries for the PC and for Android, built by
`native/scripts/build-occt.sh`) are committed; painting (E3) may be merged too — the
orchestrator says so in your prompt.

Read first: the report of step O, `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/O.json`
(prefixes, link order, pinned commit, patches, sample files in `native/tests/data/step/` including
the damaged ones in `bad/`, the symbol checks in `native/scripts/occt/`, and its open issues: the
size of the STEP reader in the library, OCCT exceptions that are not `std::exception`, crashes on
damaged files, the non-ASCII part names), and the reports of the engine steps in the same
directory for the facade's current API.
Where a report and the code differ, the code is authoritative. App tests in MAIN only with
`-PslicyLan=/home/user/Slicy/.work/lan5/it.properties`; `:app:compileDebugUnitTestKotlin` is
enough to see that the app compiles.

## Goal

"Füge die Unterstützung für STEP-Dateien hinzu."

**A STEP file must never be able to crash the app.** Step O showed that OCCT 7.6 crashes with
SIGSEGV or a stack overflow on damaged or crafted files (`native/tests/data/step/bad/`; 126 of 480
mutated samples crashed, some of them pass OCCT's model check), and that this cannot be caught
inside the app's process (a signal handler for SIGSEGV would fight Android's runtime, which uses
SIGSEGV itself). So the conversion of a STEP file into triangles runs in a separate process that
may crash: on the phone an isolated service process of the app (`android:isolatedProcess`, built
in step A6), on the PC a child process. This step provides the engine side of that design.

## Work

1. **Un-stub STEP** in the headless build: `native/patches/bambustudio-headless.patch` currently
   replaces upstream's STEP functionality with a stub — restore upstream's real reader
   (`src/libslic3r/Format/STEP.cpp`, as Bambu Studio uses it) with as little patching as
   possible, wire OCCT into `native/CMakeLists.txt` for the PC and the Android build (static,
   only what is needed; `--gc-sections` so that unused OCCT code does not stay in the library),
   and make `native/scripts/build-host.sh`, `build-android.sh` and the fetch/dependency scripts
   build everything from nothing in the documented order (update the comments at the top of the
   scripts; the README's build section is not yours — put the changed build instructions into
   your report). The scripts' `SLICY_WORK_DIR`/`SLICY_BUILD_DIR` overrides keep working.
2. **Conversion that can run apart, and import of its result.** (a) A conversion entry point that
   needs no project, no profiles and no engine session: it reads a STEP file (from a path or an
   open file descriptor — an isolated Android process can only use descriptors it is given; OCCT
   can also read from a stream) and writes the result to another descriptor/path: the objects and
   parts as upstream's `load_step` path makes them (names — keep non-ASCII names as UTF-8, O found
   that upstream turns them into numbers or U+FFFD; fix that in the patch —, assemblies, colours if
   upstream takes them over, transforms, units like upstream, split compound decided here), in an
   intermediate format you choose (document it; versioned; bounded sizes checked on reading).
   Expose it through JNI as a static call usable in a process where no engine was initialised,
   and through `slicy_cli` (a `step-convert` command). (b) The engine imports such a result into
   the scene like any other file (placement, import info with objects, triangles, unit hint),
   with a clear error (code `file`) for a broken result. (c) `open_file` with `.step`/`.stp` (any
   case) in the engine itself may stay for the CLI and tests, but document that the app must use
   (a)+(b). Import options as Bambu Studio's STEP import dialog has them:
   linear deflection, angle deflection and "split compound" (`load_step(…, linear_defletion =
   0.003, angle_defletion = 0.5, isSplitCompound = false)` in `Format/STEP.hpp`), with upstream's
   defaults; the app will offer a simple quality choice (fine / normal / coarse) mapped to
   deflection values that you recommend in the report, and "Körper als einzelne Objekte".
   Clear errors for broken or empty files (error code `file`) where the reader reports them; the
   import info describes the file like the other formats (objects, triangles, unit hint if any).
   Catch OCCT's `Standard_Failure` (not derived from `std::exception`) everywhere the reader and
   upstream's loader thread can throw it, so that a failure is an error and not a crash wherever
   it can be caught.
3. **Progress and cancel** during the (possibly long) tessellation: upstream checks its cancel
   flag only between top-level shapes and then joins the worker, which first finishes the
   `tbb::parallel_for` over all `BRepMesh_IncrementalMesh` calls (`STEP.cpp` ~759-779, 933-938),
   so upstream's cancel returns only after all meshing. Requirement: with a heavy sample the call
   returns within 2 s on this PC after cancel — measure and report the time from cancel to return.
   A minimal patch of `STEP.cpp` is allowed for this (check the flag per solid inside the
   parallel loop, or give `BRepMesh_IncrementalMesh` a `Message_ProgressRange` whose indicator's
   `UserBreak()` returns the flag). Progress and cancel must also work for the conversion entry
   point of item 2 (the app calls it across process borders: progress as a callback or by
   polling, cancel by flag; killing the conversion process is the app's last resort). O found that
   upstream's GBK pre-processing (temp.step) is not called — confirm and say so.
4. **Leftovers of step O** (minor): (a) `native/scripts/occt/check-symbols.sh`: the Android
   allow-list skips every mangled C++ name, so a C++ dependency with network code would pass —
   accept a `_Z` import only if it demangles (llvm-cxxfilt of the NDK) to `std::`, `__cxxabiv1::`,
   operator new/delete or typeinfo/vtable/VTT of such names, or list and compare the mangled names
   too; (b) `native/scripts/occt/README.md` wrongly says STEP.cpp writes temp.step for GBK files —
   correct it. Run the symbol checks on the final libraries.
5. **No network symbols**: the library must still import no socket or network function — check the
   final `libslicy.so` for Android with `llvm-readelf`/`nm` and list the imported symbols that are
   new compared to the committed library. Still only `liblog`, `libm`, `libdl`, `libc` as NEEDED;
   16 KB page alignment unchanged; report the size before/after (and the size of the APK's
   compressed library if you can measure it). If the size grows a lot, apply what O measured
   (e.g. `-Oz` for OCCT) only with numbers that justify it.
6. **THIRD_PARTY_NOTICES.md**: OCCT 7.6.0 (LGPL-2.1 with the Open CASCADE exception — including
   the prominent notice the exception asks for —, source, our patches) and the embedded parts
   listed in O's report (delabella MIT, `Standard_Strtod` with David M. Gay's notice reproduced,
   `FlexLexer.h` BSD, the Bison exception of `step.tab`, Unicode data), with their licence texts
   or references as they require.

## Tests

In `engine/src/test`: every sample in `native/tests/data/step/` (solids/triangle counts and
bounding boxes as expected — counts, volumes and bounds with a tolerance, O found that triangle
lists differ between x86_64 and arm64), names including the non-ASCII ones, a slice of an imported
STEP part, an assembly, split compound on and off, inch units, a broken file, an empty file,
**every file in `bad/` converted in a child process** (a separate JVM that loads the library and
calls the JNI conversion, and `slicy_cli step-convert`): the child may crash, the test process
survives and reports the failure as a file error; a converted result imported into the scene equals
a direct in-process import of a good file; the cancel latency with a
heavier generated file (many spheres/fillets — generate it with a small OCCT writer tool if
needed), the three quality levels (triangle counts ordered). The same samples through the ARM
`slicy_cli` under `qemu-aarch64-static` with equal results. Everything of the earlier steps still
green.

## Done means

- `:engine:test` passes (counts); both libraries build from the scripts.
- Additive API proof (as in E2a: diff of `NativeEngine.kt`/`slicy_jni.cpp` against
  `$(cat /tmp/claude-0/s/909065034985/scratchpad/brief/bases/E4)` without removed or changed
  lines; JSON only gains keys; `:app:compileDebugUnitTestKotlin` passes).
- The report contains the conversion API and its intermediate format (exactly enough for the app
  step to build the isolated service without reading the C++ code: JNI signatures, which calls
  need no initialised engine, descriptor/path handling, progress and cancel, error codes), the
  symbol check, the sizes, the cancel latency, the recommended quality values, the new import
  options (JSON names, defaults), the build order, and
  `sha256sum native/.work/build/host/libslicy.so` of the final build.
