# Step E1 — the engine supports every Bambu Lab printer of the profiles

Tree: MAIN (`/home/user/Slicy`). You may change `native/` (not `native/scripts/build-occt.sh`,
`native/scripts/fetch-sources.sh` or anything about OCCT/STEP — another agent builds the OCCT
libraries in parallel; do not touch the STEP parts of the patch), `engine/`, and the build
products `app/src/main/assets/engine-resources.zip*` and `app/src/main/jniLibs/`. Nothing else
in `app/`.

## Goal

Version 1.0.0 bundles and handles only the H2D. After this step the engine facade
(`slicy::Engine`, JNI, Kotlin `:engine`) works for all 16 printer models of the bundled Bambu
Studio profiles (X1 Carbon, X1, X1E, P1P, P1S, A1 mini, A1, H2D, H2D Pro, H2S, P2S, H2C, X2D,
A2L, H3C, P3C), with every nozzle size the profiles offer.

## Work

1. **Profiles.** `native/scripts/bundle-resources.py`: by default bundle every model of
   `machine_model_list` (keep `--model` to restrict). Bundle again into `native/.work/resources`
   and `app/src/main/assets/engine-resources.zip` (+ its version file). Report file count and
   size before/after, and the engine's start time (initialize) before/after on the PC.
2. **No H2D assumptions.** Find every place in `native/src/` and `engine/src/main` that assumes
   the H2D or two nozzles (default printer, `printer_model_id`, filament → nozzle map, nozzle
   volume types, main extruder, per-nozzle printable areas, exclude areas, wipe tower placement,
   flush volumes, bed types offered, thumbnails, the metadata written into the `.gcode.3mf`, the
   slice summary) and make it follow the selected printer preset. The initial selection when
   nothing was chosen stays "Bambu Lab H2D 0.4 nozzle" (existing users). Single-nozzle printers
   must work with one and with several filaments (AMS: prime tower, flushing). Look at how
   upstream treats printers with more than two nozzles or a nozzle rack (H2C and whatever else
   the profiles describe that way); make slicing work with sensible defaults and report limits
   honestly.
3. **Catalog.** The catalog JSON gains what an app needs for a model choice: a list of printer
   models (name, model_id as the printers announce it, nozzle diameters, number of nozzles, bed
   size x/y/z, anything else you find useful such as the series), next to the existing list of
   printer presets. Purely additive: existing fields keep their meaning.
4. **Changing the printer** with a scene and project filaments present: process preset moves to
   a compatible one (same layer height/name pattern where possible), each project filament moves
   to the equivalent preset of the new printer (same material/vendor; colours stay; nozzle
   assignment clamps to the nozzles that exist), objects stay and are put back onto the new bed
   if they no longer are inside (re-arranged or centred — report what you chose), overrides
   that no longer apply are dropped, any slice result is invalidated. Nothing may crash when
   switching back and forth between a small single-nozzle printer and the H2D.
5. **Kotlin `:engine`.** Typed models and wrapper functions for everything new (additive).
6. **Tests.** Automated, in `engine/src/test` (they run against the PC build): for every model's
   default 0.4 mm preset — select, import `cube20.stl`, slice, expect a printable result with
   plausible time/weight, the model id of that printer in the result, and all toolpath
   coordinates inside that printer's bed; at least one other nozzle size on three models; a two
   filament job (two objects, different filaments) on a single-nozzle printer and on the H2D;
   printer changes back and forth with a scene (including A1 mini 180 mm with an object that
   only fits the bigger bed); the multi-plate/sample project import still works. Also inspect
   one produced `.gcode.3mf` per printer family with a script (unzip: `Metadata/plate_1.gcode`
   header, `slice_info.config`, `project_settings.config`) and report what identifies the
   printer there.
7. **Phone build.** Run `native/scripts/build-android.sh` (read it first; `JOBS=3`), and prove
   the new bundle works with the ARM build: slice the cube for one non-H2D printer with the ARM
   `slicy_cli` under `qemu-aarch64-static`. Leave the new `libslicy.so` where the script puts it.

## Done means

`:engine:test` passes with the new tests (give counts); the per-printer table (printable, time,
layers, bed) is in your report; `slicy_cli` and the JVM wrapper expose the new catalog data; the
Android library builds; no existing JNI signature changed (`git diff` of `NativeEngine.kt` and
the JNI table shows only additions).
