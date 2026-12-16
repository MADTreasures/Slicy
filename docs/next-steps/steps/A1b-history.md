# Step A1b — the history (Verlauf), job snapshots for the 3D view, and the complete info-box audit

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). You may change `app/` except
`app/src/main/kotlin/.../gl/`, `app/src/test/.../gl/` (a parallel step), and the build products
`app/src/main/assets/engine-resources.zip*`, `app/src/main/jniLibs/`. Do not change
`printerlink/` or `engine/`. Step A1a (new look, tabs, dashboard layout, info-box component)
is committed in this tree — read its code, its report
(`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/A1a.json`), its notes and screenshots
(`/tmp/claude-0/s/909065034985/scratchpad/agents/A1a/`) first, and keep its design system.
Test settings for this tree: `-PslicyLan=/home/user/Slicy/.work/lan2/it.properties` and the
host library your prompt names. After this step the work splits into two trees: this tree
continues with printer models, plates, painting and STEP import (and owns the workspace, the
send flow, the printer settings and the history); a second tree, branched from this one after
you, builds the dashboard's live view and camera (and owns the dashboard). Put the history logic
into new classes, keep the hooks into existing files small, and put new strings into new files
`app/src/main/res/values/strings_a1b.xml` and `app/src/main/res/values-de/strings_a1b.xml` (fewer
merge conflicts later).

## Part 1 — Verlauf: the jobs sent from this phone

1. **Store** (`core/JobStore` or similar; app-private storage, nothing leaves the phone, the
   existing backup exclusion covers it): one record per job sent to a printer — id, name, time
   sent, printer (name, model, serial), plate number, estimates from the slice result (time,
   filament weight/length per filament with colours and materials, layers, height), the name
   of the file on the printer, the outcome as far as the app observed it (sent → printing →
   finished / failed / cancelled, with the time; "unknown" when the app was not connected),
   a thumbnail (the plate picture that the `.gcode.3mf` already contains —
   `Metadata/plate_<n>.png`), the print file itself for "send again", and a **snapshot of the
   3D scene** of the sliced plate (see part 2). Robust against crashes while writing (write
   aside, then rename), against corrupt or half-written records (skip, never crash the tab),
   and bounded: print files are kept for the newest jobs only (the newest 5 or 500 MB, whichever
   is less), job snapshots under a total cap (300 MB, oldest dropped first; the record keeps its
   thumbnail), records and thumbnails longer (200) — document the rules (they go into the README)
   and show the user in the detail view whether the file and the 3D data are still there.
2. **Recording**: when a job has been uploaded and started successfully (the existing send
   flow in `PrinterRepository`), write the record; afterwards follow the printer's status
   while the app is connected and update the outcome of the matching job (match by the job
   name/file name the app sent, the id if the printer echoes it, and plausibility in time).
   No background polling beyond what the app already does.
3. **Verlauf tab**: list, newest first, grouped by day, with thumbnail, name, printer, time,
   estimate and an outcome chip; empty state; detail screen with a big picture area (a slot
   for the 3D view of the snapshot — until the GL step is merged show the thumbnail), all
   facts, and the actions "Erneut senden" (opens the send screen with the stored file for the
   active printer, with the usual filament mapping and the plate the record names; only while
   the file exists and the printer model fits the file) and "Löschen" (with confirmation);
   "Verlauf leeren" in the tab's menu. The big picture area is a slot (a `@Composable`
   parameter, like A1a's hero slots) that a later step fills with the 3D view of the snapshot;
   until then it shows the thumbnail, and without a snapshot the thumbnail plus one short line
   with ⓘ.
4. The dashboard (Drucker tab) gets access to the record that belongs to the job the printer
   is running (for the hero in the next step); show its thumbnail in the 3D slot for now when
   there is one.

## Part 2 — job snapshot

A compact binary file per job with what a 3D view of the job needs later — for the plate that
was sent (the record stores the plate number; with one plate per project today that is plate 1,
a later step adds several plates, so do not assume "the current plate" in the format): bed
(size, areas),
for each object copy on the sliced plate its mesh (positions, indices), its 4×4 matrix and its
colour(s), the print heights of the layers (from the tool paths' `layerZ`), the total height,
the plate number. Written off the main thread when the job is recorded, from the data the
`EngineRepository` already holds for the sliced scene (do not slice again; if the scene has
changed since slicing — the app invalidates the result then — there is nothing to send
anyway). A reader that returns plain arrays. Versioned header, size limits, and a test that a
written snapshot reads back identically. Large scenes: stream, do not build one big array.

## Part 3 — info boxes: finish and prove

Audit every screen and dialog (old and new): no static explanation or operating hint may be
visible without a tap on a ⓘ. Make a table of every string in `values/strings.xml` with its
role (label, value, state, short dynamic warning, explanation behind ⓘ) in
`/tmp/claude-0/s/909065034985/scratchpad/agents/A1b/strings.md`; fix what A1a missed; engine
tooltips of settings and the long texts of engine warnings included. Add a test that fails
when an explanation string is on screen without its info box being open — walk through all
screens in a journey and check the visible texts against the list of explanation strings — and
a test that every ⓘ on those screens opens a box with non-empty German and English text.
Build both tests data-driven (a list of explanation strings and a list of screens/journeys) so
that later steps and the final audit can extend them for the screens they add.

## Tests and checks

Unit tests for the store (ordering, bounds, corrupt records, concurrent write/read, outcome
tracking with status sequences from the stand-in printer, matching rules) and the snapshot;
journey: send a job to the stand-in printer → it appears in Verlauf with thumbnail → detail →
send again → delete; the dashboard shows the job. All existing tests stay green.
`:app:testDebugUnitTest` (whole suite), `:app:lintDebug`, `:app:assembleDebug`,
`scripts/check-android-api.py`. Look at the screenshots of the new screens.

## Done means

All app tests pass (counts), lint clean; the report describes the store's rules and file
layout, the snapshot format and reader API (the next step turns snapshots into the 3D hero),
how a running job is matched to a record, and lists the strings moved behind ⓘ in this step.
