# Step M1 — painting and plates together in one engine

Tree: MAIN (`/home/user/Slicy`). You may change `native/` (not the OCCT/STEP files of step O),
`engine/`, and the build product `app/src/main/jniLibs/`. Nothing else in `app/`.

## Situation

Two lines of engine work were built in parallel and are now merged:

- **Plates** (steps E2a and E2b, MAIN): several plates per project, slicing and exporting all
  plates, loading g-code files, nozzle grouping. Reports:
  `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/E2a.json` and `reports/E2b.json`.
- **Painting** (steps E3a and E3b, branch `work/paint`, built on E1 without plates): paint
  sessions for colours, supports and seams, fill tools, the rules of each kind, slice proofs.
  Reports: `reports/E3a.json` and `reports/E3b.json`.

The orchestrator has done the textual merge and committed it as the base of this step
(`$(cat /tmp/claude-0/s/909065034985/scratchpad/brief/bases/M1)`): conflicting blocks were kept
from both sides, nothing else was changed. The merged code compiles, but nobody has yet checked
that the two features work together. That is this step. Read the four reports and the merged code
first; where a report and the code differ, the code is authoritative.

Known facts:
- E2a keeps every copy in plate-local coordinates and records its plate in
  `Engine::Impl::instance_plates`. There are no world offsets per plate. Painting rays (E3a) are
  in the coordinates of the copy they target, so they should work on any plate unchanged. Prove it.
- E3a refuses some calls while a paint session is open (`Engine::Impl::refuse_while_painting()`:
  `clear_scene`, `add_model_file`, `remove_object`, `slice`; `refuse_fewer_filaments` in
  `set_filaments`). E2a's and E2b's calls did not exist for E3a and have no such guard yet.

## Requirements

1. **Guards for the plate calls.** Decide for every call that E2a and E2b added (list them all in
   the report with the decision and the reason), following E3a's rule: a call that deletes
   objects, moves copies between plates, replaces the scene, or slices must refuse while a session
   is open, with the same error code (`paint_session`). Examples: `remove_plate`, `move_to_plate`,
   `arrange_all`, `move_outside_to_new_plates`, an import with `keep_plates`, slicing all plates,
   exporting. Calls that change none of this must keep working during a session and must not end
   it. Examples: `plates_json`, `add_plate`, `rename_plate`, `select_plate`, `plate_thumbnail`, and
   loading a g-code file (E2b promised that this neither ends nor refuses a session). Each
   refusal needs a test.
2. **Painting on any plate.** A session on an object whose copy lies on another plate than the
   current one works: a ray at that copy's plate-local position paints that copy's triangles;
   copies on different plates share the object's paint; `paintDisplay`, `objectPaint` and
   `objectMesh` are consistent with it. Moving a painted object to another plate (after the
   session) keeps its paint. Removing a plate whose objects are painted, and arranging all plates,
   leave the remaining objects' paint intact.
3. **Plate data counts painted filaments.** The filaments that a plate uses must include the
   filaments used only through colour painting, as upstream's `PartPlate::get_extruders` and
   `ModelVolume::get_extruders` do. Today's computation predates painting, so check it. The
   following must follow from the plate's real filament set, painting included: `plates[].filaments`,
   whether a plate needs a prime tower and where it goes, the nozzle grouping and filament maps
   per plate (E2b), the export's per-plate filament lists and maps, and the plate summary.
   Write a test: an object painted with a second filament, alone on plate 1, gets a prime tower and
   two filaments in its plate entry and in the export. Its g-code changes tools there.
4. **Filament changes across plates.** E3b's remapping of colour states when a filament is
   removed or reordered must keep every plate's data consistent: filament lists, maps, prime tower
   need, and slice invalidation of the affected plates. Test with two plates painted with
   different filaments.
5. **Slicing and export with painting.** Slice all plates of a project that has painted colours on
   plate 0, a support enforcer (manual support type, E3b's fix) on plate 1, and a seam enforcer on
   plate 2. Check each plate's g-code as E3b's slice proofs do, and check that the export
   (`.gcode.3mf`) is read by upstream's reader with every plate. For the project file round trip,
   use the test hook E3a and E3b use (CLI `save-project`) or the export, whichever writes the
   model with its paint. Re-import with `keep_plates`: plates, placements and all three paint
   kinds must survive.
6. **Thumbnails.** Check what upstream's plate thumbnail shows for a colour-painted object (the
   painted colours or only the base filament) and make `plate_thumbnail` do the same. Say which,
   with file:line.
7. **API.** The JNI table and `JNI_OnLoad` must register both blocks: plates first, then painting,
   each in its own order. `NativeEngine.kt` and the Kotlin `EngineSession` must expose both. Prove
   that the API is additive against BOTH parents of the merge commit: diff
   `NativeEngine.kt`/`slicy_jni.cpp` against each parent, and show that every line removed relative
   to one parent exists unchanged in the other parent. The scene JSON keeps the keys of both
   sides. The library must load in the tests: a missing registration makes `JNI_OnLoad` fail.
8. **Memory and time.** Measure peak RSS of `slicy_cli` for an open colour session on the
   1M-triangle mesh with three plates of copies, followed by slicing all plates after applying.
   Compare it with E3a's number (about 89 bytes per triangle per session) and with E2b's.

9. **Merge notes of E3b** (its report, `impl.notes_for_next` and `rounds[0]`):
   - `remove_filament` and `reorder_filaments` must also renumber every per-plate setting that
     names filaments, if MAIN stores or applies any. Examples: `first_layer_print_sequence`,
     `other_layers_print_sequence`, and E2b's per-plate filament maps. Do it as upstream's
     `PartPlate::update_first_layer_print_sequence_when_delete_filament` and its callers do.
     The PAINT engine had no such settings.
   - Both calls walk every plate's custom g-code items (`plates_custom_gcodes`). Check this
     against MAIN's plate removal and reordering. A test removes plate 0 of a project with
     colour changes on plates 1 and 2, then removes a filament.
   - `support_enforcers_json(object, process, session, model)` is called from `scene()`.
     Every object of every plate gets its `support_enforcers`.
   - Test cleanup: E3b's `TestFiles.removeWorkDirectory` must run in `@AfterClass` of every
     MAIN engine test class that creates a `slicy-*` work directory (EngineTest,
     PrinterModelsTest, E2a's PlatesTest, E2b's classes, your new class). After a full
     `:engine:test` no new `/tmp/slicy-*` directory may be left. Never remove one that a test
     of this run did not create.
   - Tests that pick `slicy_cli` output lines by their first JSON key break when a key is added
     (keys are sorted). Use `PaintTest.linesWith(output, key)` everywhere.

## Tests

Put the tests of requirements 1–6 in a new test class in `engine/src/test`, for example
`PlatesPaintTest`. Every existing test of E1, E2a, E2b, E3a and E3b must stay green.
Follow the BRIEF's rule on deleting files: never follow links. After your test runs the shared
profiles directory must still have 2874 files and checksum `9d7d8169d3693ebe`, computed the way
`native/scripts/bundle-resources.py` does.

## Done means

- `:engine:test` passes. Give the count per test class.
- The host build (`native/scripts/build-host.sh`, default build directory) and the Android build
  (`native/scripts/build-android.sh`) succeed. The phone library imports no socket or network
  functions (compare the import list with E3a's and E2b's).
- The additive API proof of requirement 7.
- `:app:compileDebugUnitTestKotlin` passes.
- The report lists every guard decision, the plate-filament fix and what it changes, the
  thumbnail decision, the memory numbers, and `sha256sum native/.work/build/host/libslicy.so` of
  the final build.
