# Step E2a — several build plates in the engine: the plate model

Tree: MAIN (`/home/user/Slicy`). You may change `native/` (not the OCCT/STEP files of step O:
`native/scripts/build-occt.sh`, `native/scripts/occt/`, `native/tests/data/step/`, OCCT build
directories), `engine/`, and the build product `app/src/main/jniLibs/`. Nothing else in `app/`.

Read first: step E1's code and report `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/E1.json`
(printer change rules, `refit_objects`, nozzle racks, the catalog fields). Where a report and
the code at your base commit differ, the code is authoritative. Painting (step E3) is being
built at the same time in another tree (`work/paint`) on top of E1; both branches will be
merged after you — keep your changes focused, add new code in new functions/files where
reasonable, and do not reformat existing code.

Do not run `:app` tests in this tree unless you use the stand-in reserved for MAIN
(`-PslicyLan=/home/user/Slicy/.work/lan5/it.properties`); to see that the app still compiles,
`:app:compileDebugUnitTestKotlin -PslicyHostLib=/home/user/Slicy/native/.work/build/host` is
enough.

## Goal

"Ermögliche mehrere Druckplatten pro Druckauftrag" — like in Bambu Studio, a project has
several plates; the user distributes objects over them. This step builds the plate model and
its management; slicing and exporting several plates is the next step (E2b).

Upstream keeps plate logic in GUI code (`src/slic3r/GUI/PartPlate.*`, `Plater.cpp`), which our
headless build does not contain; `libslic3r` has the storage side (`PlateData`, `StoreParams`,
`store_bbs_3mf`/`load_bbs_3mf` in `Format/bbs_3mf.*`), `Print::set_plate_index/origin`, and the
command line tool `src/BambuStudio.cpp` shows how plates are handled without a window. The
facade already knows Studio's plate grid for importing one plate of a project
(`engine_scene.cpp`: `PLATE_GAP`, `plate_columns`) and writes one `PlateData` on export
(`engine_slice.cpp`).

## Requirements

1. **Model.** A project has 1..n plates (cap as upstream does — check `PartPlateList`'s maximum).
   Every instance of every object belongs to exactly one plate. One plate is the *current*
   plate: every existing scene function (scene JSON, object tools, arrange, drag, instance count,
   prime tower box, "inside" checks, slicing as it exists today) acts on it and keeps its
   meaning, so that the existing app keeps working unchanged with one plate. Coordinates the app
   sees stay plate-local (0..bed size).
2. **API (additive):** list plates (index, name, numbers of objects/instances, filaments used,
   everything inside?, sliced state and summary — the summary slot stays empty until E2b), add,
   remove (with its objects — say how; the last plate cannot be removed), rename, select the
   current plate, move an object (all its copies) or a single copy to another plate (it gets a
   free place there, like a newly added object), arrange the current plate (exists) and arrange
   **all** plates (objects that do not fit move to following plates; new plates as needed —
   look at how upstream arranges into several bins). Adding files or copies when the current
   plate is full: keep today's behaviour (reported as not placed) and offer through the API what
   the app needs to put the rest on a new plate.
3. **Scene JSON** gains the plate list and the current plate; objects/instances keep their
   indices and gain the plate they are on; copies of one object on several plates must be
   represented without ambiguity. A thumbnail per plate (the software renderer in
   `thumbnail.cpp`).
4. **Import of projects** (`import_pending` / `ImportOptions`):
   - **keep the 1.0.0 meaning of `plate = 0`**: all objects of all plates of the file onto the
     current plate, placed as 1.0.0 does (`engine_scene.cpp` around the `plate == 0` path) — the
     app's existing "Alle Platten" choice relies on it;
   - new option `keep_plates` (default false): with `plate = 0, keep_plates = true` the file's
     plates are created with their names and the objects where the author had them; when the
     scene is not empty, they are appended after the existing plates (or say why otherwise);
   - `plate = n` (one plate of the file) works as before;
   - the import info reports per-plate settings of the file that this engine does not apply per
     plate (e.g. a plate's own bed type or print sequence), so that the app can tell the user;
   - a JSON options document of 1.0.0 (`{"plate":0,...}` without the new key) gives exactly the
     1.0.0 result (test it).
   Plain geometry files go to the current plate as now.
5. **Printer change** (E1) handles all plates (refit per plate); prime tower position per plate.
6. **Kotlin `:engine`:** typed models and wrapper functions (additive; data classes only gain
   parameters with defaults at the end). **CLI:** `slicy_cli` commands for the new functions.

There is no real multi-plate Bambu Studio project on this machine (checked: the upstream tree's
3MF files have at most one plate). Use E1's `TestProjects.twoPlates` (Studio layout), extend it
(three plates, names, a plate with a copy of an object that is also on another plate) and list
"import of real Studio multi-plate projects" as unverified.

## Tests

Automated in `engine/src/test`: plates add/remove/rename/select; moving objects and single
copies between plates; arrange-all with more objects than fit on one plate (small bed); import
with `plate = 0` (1.0.0 result, checked against the 1.0.0 binary's scene JSON if you can run it:
`/tmp/claude-0/s/909065034985/scratchpad/agents/E1/slicy_cli-before` with its bundle), with
`keep_plates`, and with `plate = n`; printer change with objects on several plates; scene JSON
of every case; existing tests unchanged and green.

## Done means

- `:engine:test` passes (counts); `JOBS=3 bash native/scripts/build-host.sh` and
  `JOBS=3 bash native/scripts/build-android.sh` succeed.
- Additive API, shown in the report: `git diff $(cat /tmp/claude-0/s/909065034985/scratchpad/brief/bases/E2a) -- engine/src/main/kotlin/io/github/madtreasures/slicy/engine/NativeEngine.kt native/src/jni/slicy_jni.cpp`
  has no removed or changed line; the catalog, scene and import-info JSON of the base binary and
  the new binary for the same inputs differ only by added keys (script output in the report);
  `:app:compileDebugUnitTestKotlin` passes in MAIN.
- The report documents the new API precisely (functions, JSON fields, rules: which plate is
  current after add/remove/import/arrange-all, what happens to objects of a removed plate) — the
  app step builds the plate strip from it — and gives `sha256sum native/.work/build/host/libslicy.so`
  of the final build.
