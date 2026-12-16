# Step A7 — 3D view of print jobs that were not sent from this phone

Tree: APP2 (`/home/user/Slicy/.work/app2tree`, branch `work/app2`). Same ownership rules, commands
and settings as step A2a (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/A2a-dashboard-3d.md`;
Gradle log names start with `A7-`, screenshots into
`/tmp/claude-0/s/909065034985/scratchpad/agents/A7/shots`, new strings into `strings_a7.xml`). Do not
change `printerlink/`, `engine/`, `native/`. `core/EngineRepository.kt` belongs to the APP tree: put
the loading into a new class of this tree that uses the engine through the existing session
mechanism, with at most a small hook in `EngineRepository` (listed in your report).

Read first (where a report and the code differ, the code is authoritative), in
`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/`: the engine's g-code loader (`E2b.json`,
part 2: tool paths + summary from a g-code file, progress, cancel, memory, that it touches no
project state and no paint session); the print-file download of `:printerlink` (`N1.json`:
`PrinterSession.fetchPrintFile`, `download`, `listFiles`, `PrintJob.printFileCandidates`); the
dashboard hero and its seam for foreign jobs (`A2a.json`); G1's job view with tool-path input
(`G1.json`).

## Goal

The live 3D view of the dashboard (A2a) works only for jobs sent from this phone, because only for
those the app has the model. Printers also run jobs started from Bambu Studio on a PC, from the
printer's screen or from its storage. For those the app fetches the print file from the printer over
the local network (FTPS, the printer's own file server), takes the plate's g-code out of it and shows
the tool paths in 3D, printed up to the current layer — so the live view works for every job, as far
as the printer gives the file out.

## Work

1. **Fetch** — when the dashboard shows a running or paused job without a matching history record
   (or the record's plate differs from the plate the status reports), load automatically if the file
   is below a size limit (decide, e.g. 200 MB, and check free space); above it, ask once. A cancel
   button; no new setting. Use `fetchPrintFile` (or the candidate list) with progress; the file goes
   to the app's cache, is tied to the job (name/id, plate, printer) and is deleted when the job is
   over or replaced (keep at most one or a small bounded cache). "Not on the file server" (jobs in
   the printer's internal storage) is a state with the explanation behind ⓘ, not an error dialog.
2. **Extract and load** — take `Metadata/plate_<n>.gcode` of the running plate (the status names the
   plate or the g-code file; else plate 1) out of the `.gcode.3mf` (streaming, no full unpack into
   memory; also accept a plain `.gcode` job), load it with E2b's loader without disturbing the user's
   project in Dateien (also not an open paint session), and feed the tool paths and layer heights to
   the hero through A2a's seam. Progress follows the printer's layer as for own jobs.
3. **Thumbnail on the way** — while loading, show the plate picture from the archive
   (`Metadata/plate_<n>.png`) if present.
4. **Robustness** — when Dateien needs the engine (slicing, painting, importing), cancel or park the
   background load and resume it afterwards; a huge or broken file: one short line + ⓘ; the printer
   goes offline during the download: stop, keep nothing half. Memory: release the tool paths when the
   dashboard is not visible for a while or the job ends.
5. **Strings** German and English complete; explanations behind ⓘ; extend A1b's info-box test lists
   with your states.

## Tests

- Unit tests: plate/g-code entry selection from status fields, cache rules, size limits, the
  park/resume rule.
- Journey tests with the stand-in printer: place a `.gcode.3mf` made by the app's engine in the
  stand-in's FTP directory under the name the fake status reports, report a running job → the
  download starts → the tool paths appear (GL helper screenshot) and the progress follows reported
  layers; a job whose file is missing → the state line; cancel during the download; the user's
  project in Dateien (and an open paint session) is unchanged afterwards.
- The rig-based tests ran (0 skipped). Whole app suite, lint, API check.

## Done means

All app tests pass (counts; 0 skipped in the rig tests), lint and API check clean; the report
describes the flow, the cache and size rules, the strings added, every file changed that this tree
does not own (with a reason), and what only a real printer can confirm (where each family keeps the
job file, transfer speed, internal-storage jobs).
