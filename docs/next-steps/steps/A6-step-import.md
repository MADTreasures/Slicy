# Step A6 — opening STEP files in the app

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). Same ownership rules, commands and
settings as step A3 (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/A3-models.md`;
Gradle log names start with `A6-`, screenshots into
`/tmp/claude-0/s/909065034985/scratchpad/agents/A6/shots`, new strings into `strings_a6.xml`). Do not
change `printerlink/`, `engine/`, `native/`. Additional test property:
`-PslicyStepSamples=/home/user/Slicy/native/tests/data/step` (pass it from `app/build.gradle.kts` as
a system property like the other `slicy*` properties; skip with `Assume` when missing; small samples
may also be copied to `app/src/test/resources`).

Read first (where a report and the code differ, the code is authoritative): the engine's STEP
support (`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/E4.json`: accepted extensions, the
import options — linear/angle deflection, split compound — and the recommended quality values,
progress and cancel, errors, import info), and this tree's earlier reports (`A1a.json` … `A5b.json`).

## Goal

"Füge die Unterstützung für STEP-Dateien hinzu": the user opens `.step`/`.stp` files exactly like
STL/3MF/OBJ — from the file picker in Dateien, with "Öffnen mit" and "Teilen" from other apps — and
gets the parts on the plate, ready to slice.

## Work

1. **File types** (`core/ImportFiles`, `core/Documents`): add `.step`/`.stp` (any case) to the known
   extensions; teach the content sniffing (today: ZIP → 3MF, STL detection) the STEP header
   `ISO-10303-21;`, so that a STEP file without a usable name is recognised like an STL is today. The
   picker offers the STEP MIME types (`model/step`, `application/step`, `application/x-step`,
   `application/p21`) and the generic types other apps use; a generic type is fine when the name or
   the content identifies STEP — never accept a file only because of a generic type.
2. **Manifest**: intent filters for VIEW and SEND/SEND_MULTIPLE with the STEP MIME types and path
   patterns (`.step`, `.STEP`, `.stp`, `.STP`, …) like the existing STL/3MF filters (content and file
   schemes as today); a file arriving while the app is open (`onNewIntent`) works like the others.
3. **Conversion in an isolated process** — a STEP file must never be able to crash the app (step O
   found that damaged files crash OCCT with SIGSEGV or a stack overflow, which cannot be caught in
   the app's process). Add a bound service in its own process (`android:process=":step"`,
   `android:isolatedProcess="true"`, not exported): it loads the engine library and runs E4's
   conversion entry point on the STEP file the app hands over as a `ParcelFileDescriptor`, writing
   the result into a descriptor the app opened in its cache; progress and cancel go over the
   binder. The main process then imports the result with E4's import call. If the service process
   dies (crash, out of memory — `DeadObjectException`/`binderDied`) or does not answer in time,
   the import ends with the short error line, the half-written result is deleted, the scene is
   unchanged and the app keeps running; cancel unbinds and, if the conversion does not stop within
   a few seconds, lets the process go. The isolated process has no permissions and no network.
   Nothing else runs there. The main engine never reads a STEP file itself.
4. **Import flow**: progress and cancel for the possibly long
   tessellation; clear errors for broken/empty files (one short line, details behind ⓘ). For STEP
   files only, the import dialog offers the quality (fine / normal / coarse, mapped to E4's
   recommended deflection values, default as E4 recommends) and "Körper als einzelne Objekte" (split
   compound). Several files at once (STL + STEP mixed) work as for STL today.
5. **Texts that list formats**: update the strings that name the supported formats (e.g. the empty
   state's title, the "wrong file type" error, the about summary) to include STEP — and OBJ wherever
   formats are listed and it is missing.
6. **Everything else unchanged**: STL/3MF/OBJ import, project import options, plates (A4), painting
   (A5) work on objects that came from STEP like on any other.
7. **Strings** German and English complete; explanations behind ⓘ (for example what STEP is and that
   the conversion to triangles happens on the phone); classify your strings and extend A1b's info-box
   test lists.

## Tests

- Unit tests for the file type detection (names, MIME types, mixed case, no extension, the STEP
  header, a non-STEP file with a `.step` name).
- Intent resolution tests for the manifest: VIEW by MIME type and by name (`.step/.STEP/.stp/.STP`);
  SEND and SEND_MULTIPLE with STL plus STEP; a share without a file name.
- The isolated service: Robolectric cannot start a second process, so test the service and its
  client in one process (Robolectric's service controller: the binder calls, progress, cancel,
  result handover), and the failure paths by simulating the death of the service
  (`DeadObjectException`, `binderDied`, a timeout) — the import ends with the error line, the
  scene is unchanged, the temporary result is gone. That a real crash stays in the child process
  is shown by E4's child-process tests; name them in your report. Check the merged manifest: the
  service is isolated, in its own process, not exported.
- Journey tests with the real engine: open each sample STEP file through the import flow (the path
  the picker and "Öffnen mit" use), check the object count and that slicing works; an assembly
  sample with split compound on and off; a broken STEP file gives the short error line and no crash;
  cancel during a long import (a heavier sample from E4 if it made one) leaves the scene unchanged;
  a file delivered while the app is open. Screenshots of the import dialog for a STEP file and of
  the plate after import — look at them.
- Whole app suite, lint, API check; the APK has no new permission.

## Done means

All app tests pass (counts), lint and API check clean; the report lists the accepted types, the
isolated service (manifest entry, protocol, failure handling), the manifest changes, the strings added/changed, every file changed that this tree does not own (with a
reason), and what only a real phone with real file manager apps can confirm (among them that a
crash of the conversion process really leaves the app running).
