# Step A4 — several build plates per job in the app (with history, sending, nozzle mapping)

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). Same ownership rules, commands and
settings as step A3 (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/A3-models.md`,
sections "Ownership" and the commands; Gradle log names start with `A4-`, screenshots into
`/tmp/claude-0/s/909065034985/scratchpad/agents/A4/shots`, new strings into `strings_a4.xml` in
`values/` and `values-de/`). Do not change `printerlink/`, `engine/`, `native/`.

Read first (where a report and the code differ, the code is authoritative), all in
`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/`: the engine's plate model and plate
slicing (`E2a.json`, `E2b.json`: functions, JSON fields, slicing of all plates, per-plate tool
paths, the multi-plate `.gcode.3mf`, import with `keep_plates`, per-plate nozzle grouping for rack
printers); `:printerlink`'s start of plate N and the nozzle mapping (`N1.json`, `N3.json`); this
tree's earlier steps (`A1a.json`, `A1b.json`, `A3.json`).

## Goal

"Ermögliche mehrere Druckplatten pro Druckauftrag": in Dateien the user works with several plates
like in Bambu Studio — sees them, adds/removes/renames them, puts objects on them, slices one or
all, previews any sliced plate, sends the job and chooses which plate the printer prints, and opens
Bambu Studio projects with several plates. Simple on a phone; a project with one plate looks and
works as before. The history and "Erneut senden" know the plate.

## Work

1. **Plate strip** in Dateien (above or below the plate view — what fits the reference's look and
   one-handed use): one chip/thumbnail per plate with its number (and name if set), the current
   plate highlighted, a state mark (empty / has objects / sliced / problem: outside, not
   printable), "+" to add a plate. Tapping selects the plate (the plate view shows it); a menu per
   plate: rename, arrange this plate, slice this plate, delete (with confirmation; the last plate
   cannot be deleted; say what happens to its objects as the engine defines). With many plates the
   strip scrolls; the current plate stays visible.
2. **Objects and plates**: move an object (all copies) or one copy to another plate (object tools:
   "Auf Platte …" with the list of plates and "Neue Platte"); "Alle Platten anordnen" (the engine
   moves what does not fit to following plates, new plates as needed); adding files or copies when
   the plate is full: offer to put what did not fit on a new plate.
3. **Slicing**: "Platte slicen" (the current one, as before) and "Alle slicen" with progress
   "Platte i von n" — through `WorkService` with its notification, the screen kept on and cancel,
   exactly like slicing one plate in 1.0.0 — and per plate the result (time, weight, filaments,
   warnings, printable). The layer preview shows the selected sliced plate (per-plate tool paths on
   request). The summary shows the totals of all sliced plates where that makes sense. Results the
   engine invalidates disappear from their plate.
4. **Export and send**: export writes the multi-plate `.gcode.3mf`. The send screen lists the
   sliced plates and the user picks the plate to print (default: the current plate); the filament
   mapping, the model/nozzle checks and the estimate refer to that plate; the start command uses
   `Metadata/plate_<n>.gcode`; the file is uploaded once. Plates that are not sliced or not
   printable cannot be chosen (one short line why, details behind ⓘ). Printing all plates as one
   job is not offered (the LAN start command addresses one plate) — say so in the report.
5. **Nozzle mapping for rack printers** (N3, with E2b's per-plate nozzle grouping): A3 left sending
   to these printers disabled. Now: when the send screen has a plate and a spool mapping for such a
   printer, request the mapping from the printer, and again after every change of plate or spool
   mapping; keep "Senden" disabled while waiting; waiting or failure as one short line with ⓘ and
   "Erneut versuchen"; put the mapping into the start command as N3 defines.
6. **Import**: for a project with several plates the dialog offers three choices — "Alle Platten
   übernehmen" (default; `keep_plates`), "Alles auf eine Platte" (the 1.0.0 behaviour that the app
   called "Alle Platten") and "Platte n". Per-plate settings of the file that the engine does not
   apply (E2a's import info) appear as one short line with ⓘ. Plain model files go to the current
   plate. Sharing/"Öffnen mit" works as before.
7. **History with plates** (A1b's store): the record stores the plate number of the sent plate; the
   job snapshot contains only that plate's instances and that plate's layer heights (ask the engine
   for that plate's tool paths when it is not the current one); the thumbnail is
   `Metadata/plate_<n>.png`; the estimates are the plate's. "Erneut senden" starts the recorded
   plate and the detail view says "Platte n". Also snapshot every other sliced plate of the sent
   file, so that a plate started later from the printer's own screen can be shown (A1b's caps
   apply; say how the records refer to them).
8. **State** across configuration changes and process death as before (current plate and plate
   list come from the engine; what the app keeps in memory survives rotation).
9. **Strings** German and English complete; explanations behind ⓘ; classify your strings and
   extend A1b's info-box test lists with your screens.

## Tests

- Unit tests for the new pure logic (plate state mapping, selection rules, send-plate choice,
  nozzle-mapping request inputs from E2b's fields, history plate fields).
- Journey tests with the real engine and the stand-in printer: (a) add files until a second plate
  is needed, move a copy to plate 2, rename plate 2, delete an empty plate 3; (b) slice all with two
  plates, preview plate 2, export and check the archive has `Metadata/plate_1.gcode` and
  `Metadata/plate_2.gcode`; (c) send plate 2 to the stand-in and check the start command's `param`
  is `Metadata/plate_2.gcode` and the uploaded file is the multi-plate archive; then Verlauf shows
  plate 2 with its thumbnail and estimate, and "Erneut senden" starts plate 2 again; (d) import a
  project with several plates with each of the three choices (a project exported by the app itself
  or E2's test project) and check plates and objects; (e) a rack printer (fake printer as H2C that
  answers the nozzle-mapping request) — the mapping is requested, "Senden" waits, the start command
  carries the mapping; no answer → the waiting line and retry; (f) a single-plate project behaves
  exactly like before (the existing journeys stay green). Screenshots of the plate strip with
  several plates, the plate menu, the move dialog, the send screen's plate choice — look at them.
- Whole app suite (incl. the info-box tests), lint, API check.

## Done means

All app tests pass (counts), lint and API check clean; the report describes the plate UI, the
rules (which plate is current after delete/import/arrange, what "Alle slicen" does with empty and
unprintable plates), the history changes, the nozzle-mapping flow, the strings added, every file
changed that this tree does not own (with a reason), and what remains unverified (a real printer
printing plate N; a real rack printer's mapping answer).
