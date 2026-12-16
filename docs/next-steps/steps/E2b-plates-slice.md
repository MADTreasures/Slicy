# Step E2b — slicing and exporting several plates; loading g-code files; nozzle grouping

Tree: MAIN (`/home/user/Slicy`). You may change `native/` (not the OCCT/STEP files of step O),
`engine/`, and the build product `app/src/main/jniLibs/`. Nothing else in `app/`. Painting
(E3) is being built in parallel in the tree `work/paint` on top of E1; it will be merged after
you — keep your changes focused and additive.

Read first: the reports of E1 and E2a (`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/E1.json`,
`reports/E2a.json`) and their code. Where a report and the code differ, the code is
authoritative. App tests in this tree only with the MAIN stand-in
(`-PslicyLan=/home/user/Slicy/.work/lan5/it.properties`); `:app:compileDebugUnitTestKotlin` is
enough to see that the app compiles.

## Part 1 — slicing all plates and exporting them

1. **Slicing.** Slice the current plate (as now) and slice all non-empty plates in one call with
   overall progress ("plate i of n" in the progress callback) and cancel. Per plate the summary
   the app already gets for one plate (time, weight, filaments, layers, warnings, errors,
   printable …) — filled into E2a's plate list. A plate that cannot be printed does not prevent
   the others; the result says which are printable. Changing anything that affects a plate
   invalidates that plate's result (invalidating all is acceptable if the simpler rule is
   correct; say which you chose).
2. **Tool paths of any sliced plate on request**, without keeping all plates' tool paths in
   memory: the engine writes each plate's g-code to its temp directory already; re-read it with
   the g-code loader of part 2 when the app asks for a plate that is not in memory.
3. **Export.** One `.gcode.3mf` with all sliced plates, the way Bambu Studio writes it (per
   plate: g-code + md5, thumbnails, `plate_N.json`, the plate entries of `slice_info.config` and
   `model_settings.config` with the right objects/instances, filament lists and maps per plate,
   printer model, nozzle data). The archive with only plate 1 must be equivalent to what 1.0.0
   wrote (compare entry lists and the plate-1 metadata of the 1.0.0 binary
   `/tmp/claude-0/s/909065034985/scratchpad/agents/E1/slicy_cli-before` with yours). A printer
   must be able to print plate N of it (`param = Metadata/plate_N.gcode`): check which entries
   the firmware and Studio need per plate from upstream's export code and the research notes.
4. **Nozzle grouping for printers with a nozzle rack** (H2C, H3C, P3C) — and wherever else
   upstream computes it: Bambu Studio sends these printers a request for an automatic nozzle
   mapping before it starts a job (`DevNozzleMappingCtrl::CtrlGetAutoNozzleMappingV0/V1` in
   `src/slic3r/GUI/DeviceCore/DevMappingNozzle.cpp`, used from `SelectMachine.cpp`), built from
   per-plate slice data of libslic3r's nozzle grouping (`nozzle_group_result`:
   used logical nozzles with extruder, diameter and volume type; nozzles by filament; the
   filament change sequence; whether the plate supports a dynamic nozzle map — written into the
   3MF by `bbs_3mf.cpp`). Expose exactly what that request needs, per sliced plate, in the slice
   summary JSON and in Kotlin, and make sure the exported archive carries it as upstream writes
   it. The network side (request, answer, start command) is done (step N3, committed in the NET
   tree; its report `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/N3.json`, read
   `impl.notes_for_next` and section B of `impl.summary`). The app will fill N3's
   `NozzleSliceContext` from your data: `usedLogicNozzles` (per logical nozzle: diameter as a
   string such as "0.4", the volume type code, the slicer's logical extruder 0 = left / 1 = right,
   the group id), `nozzlesByFilament` (keyed by 0-based filament index), `filamentChangeSequence`
   (0-based, from the g-code result) and `supportDynamicNozzleMap` — upstream's
   `DevSliceContext` names `used_logic_nozzles`, `nozzles_by_filament`, `filament_change_sequence`,
   `support_dynamic_nozzle_map`. Expose exactly these per sliced plate, with the same meaning, so
   that the mapping is a plain copy. N3 established from upstream that Studio asks only printers
   with a hotend rack (bit 60 of "fun"; SelectMachine.cpp 7344-7500) — never the H2D — so you need
   not research that again; check it only if your reading of upstream disagrees.
5. **Upstream reader check:** parse your multi-plate `.gcode.3mf` with upstream's own reader
   (`load_bbs_3mf` / `load_gcode_3mf_from_stream`) in a test or the CLI and check that it sees
   every plate with its g-code.

## Part 2 — loading a g-code file

For jobs that were not sliced on this phone the app can download the print file from the
printer and wants to show it in 3D; part 1 needs the same for per-plate tool paths. Add
(additively): load a plain `.gcode` file (the app extracts `Metadata/plate_N.gcode` from a
`.gcode.3mf` itself) with Bambu Studio's `GCodeProcessor` and return the same tool path data the
app gets after slicing (`ToolpathData`: line strips, roles, filaments, layer ends, layer
heights) plus a small JSON summary (layers, height, time estimate and filament use as far as
the file tells, printer model and nozzle if the header says so, bounding box).

- It must not touch the project: scene, plates, slice results, a pending import — and (for the
  painting being built in parallel) it must neither end nor refuse an open paint session; write
  it so that it uses no scene state at all.
- Memory: `GCodeProcessorResult` keeps every move (~130 bytes each); generate a ≥100 MB g-code
  (fine layers on a large part) and report peak RSS and time of `slicy_cli` loading it; free the
  moves after conversion as `build_toolpaths` does; state a budget and, only if it is exceeded,
  stream with your own reader of the layer/feature markers.
- Progress and cancel like the other long calls; cancel returns within 1 s (measure). Say
  whether the loader may run while other engine calls wait (the engine is single-threaded).
- No Bambu Studio g-code sample exists on this machine (checked). Use our own slices (same
  libslic3r writer) and list "g-code written by Bambu Studio on a PC" as unverified.

## Tests

Automated in `engine/src/test`: slice-all with two and three plates including one that fails
validation; cancel during slice-all; export and inspection of the archive (entries per plate,
md5 files match, metadata per plate names the right objects and filaments); re-import of our own
multi-plate file with `keep_plates` (plates and placements survive); the plate-1-only archive
equals the 1.0.0 structure; the upstream reader sees every plate; nozzle grouping fields for an
H2C, H3C and P3C job with two filaments (and the H2D if upstream computes it there); g-code
loading: tool paths of a loaded file equal those of the slice itself (same layer count, same
vertex count), a truncated file, a non-g-code file, the large-file measurement, cancel; per-plate
tool paths on request for a plate that is not current.

## Done means

- `:engine:test` passes (counts); host and Android builds succeed.
- Additive API proof as in E2a (diff of `NativeEngine.kt`/`slicy_jni.cpp` against
  `$(cat /tmp/claude-0/s/909065034985/scratchpad/brief/bases/E2b)` without removed or changed
  lines; JSON of base and new binary differ only by added keys; `:app:compileDebugUnitTestKotlin`
  passes).
- The report documents the new API precisely (functions, JSON fields, units, which plate's tool
  paths are in memory, invalidation rule, the nozzle grouping fields and how they map to
  upstream's request), the memory numbers, and gives `sha256sum native/.work/build/host/libslicy.so`
  of the final build. Name what Bambu Studio features around plates are deliberately not
  included (per-plate bed type, print sequence, locked plates, "print all plates" as one job — the
  LAN start command addresses one plate).
