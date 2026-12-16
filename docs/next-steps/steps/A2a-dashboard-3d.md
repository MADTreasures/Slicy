# Step A2a — the dashboard's live 3D view of the running job

Tree: APP2 (`/home/user/Slicy/.work/app2tree`, branch `work/app2`, branched from the APP tree
after step A1b). You may change `app/` (including `app/src/main/kotlin/**/gl/` and
`app/src/test/kotlin/**/gl/`) except the build products `app/src/main/assets/engine-resources.zip*`
and `app/src/main/jniLibs/`. Do not change `printerlink/`, `engine/`, `native/` (finished steps;
report defects in them precisely instead of patching).

**Ownership while two app trees run in parallel.** The APP tree continues at the same time with
printer models, plates, painting and STEP import. This tree (APP2) owns the dashboard: the
Drucker tab's screens and models (`ui/Dashboard*`, hero code), `gl/Job*` and the GL code G1 made
for the hero. The APP tree owns the workspace, profile/settings, printer settings
(`ui/PrinterScreens.kt`), the send flow (`ui/SendScreen.kt`, `core/PrinterRepository.kt`,
`core/PrinterSync.kt`), `core/EngineRepository.kt`, `core/PrinterStore.kt`, the history store and
its screens, `gl/PlateView`/`gl/PlateRenderer`. Do not edit files the APP tree owns; if you need
a hook in one, keep it to a line or two and list it in your report. Shared files
(`gl/Shaders.kt`, `gl/Camera.kt`, `gl/Palette.kt`, other shared GL helpers, `journey/Journey.kt`,
the fake printer of the journeys, `app/build.gradle.kts`): only add, do not change existing code.
New strings go into `app/src/main/res/values/strings_a2a.xml` and
`app/src/main/res/values-de/strings_a2a.xml`.

Read first (the reports describe the APIs you build on; where a report and the code differ, the
code is authoritative):
- A1a — the shell, the dashboard layout with its two hero slots (`hero3d`, `heroLive`, the
  full-screen request): `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/A1a.json`;
- A1b — the history store, how a running job is matched to its record, the job snapshot format
  and reader, the history detail's picture slot, the info-box tests and their lists:
  `reports/A1b.json`;
- G1 — the job view ("hero": printed part solid, the rest wireframe, glowing line at the
  progress height), its input and progress API, the layer → height helper, the GL test rig and
  the screenshot helper for GL views: `reports/G1.json`;
- N1 — status fields per printer family (layer, total layers, temperatures, fans, chamber,
  `plateIndex`/`gcodeFile`, AMS kinds, storage, capabilities): `reports/N1.json`.

The orchestrator's prompt lists what is merged into this tree and the host library to use.
Commands (override BRIEF section 5 where they differ):
```
T=/home/user/Slicy/.work/app2tree
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T A2a-<name> :app:testDebugUnitTest -PslicyHostLib=<from the prompt> -PslicyLan=/home/user/Slicy/.work/lan4/it.properties -PslicyShots=/tmp/claude-0/s/909065034985/scratchpad/agents/A2a/shots -PslicySampleProject=/home/user/Slicy/.work/sample/flowrate-test-pass1.3mf --console=plain
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T A2a-<name> :app:assembleDebug :app:lintDebug --console=plain
ANDROID_HOME=/opt/android-sdk python3 $T/scripts/check-android-api.py $T/app/build/outputs/apk/debug/app-debug.apk
```

## Goal

"Füge eine Live-Ansicht während des Druckvorgangs hinzu" and "Füge eine 3D-Ansicht der
Druckmodelle hinzu": the reference image's hero in "3D" mode — the model of the running job on a
glowing plate, printed up to the current layer, following the printer live — plus full screen,
the 3D view in the history detail, and the live values of the dashboard for every printer family.

## Work

1. **Hero "3D"** — replace A1a's interim content with G1's job view:
   - source: the history record of the running job (A1b's matching) and its snapshot, loaded off
     the main thread and cached while the job runs; the record's plate number must equal the
     plate the status reports (`plateIndex`, or the `plate_<n>` in `gcodeFile`) — otherwise treat
     the job as "no 3D data" (a later step loads foreign jobs);
   - progress follows the status: layer n of m → height (G1's helper with the snapshot's layer
     heights), nothing printed while preparing/heating, finished = full model, failed or
     cancelled = frozen at the last layer with the state shown; layer changes glide;
   - idle printer: the last job of this printer (finished) or the empty glowing plate;
   - a job without 3D data: the empty plate with one short line ("3D-Ansicht nur für Aufträge von
     diesem Telefon" or similar) and the explanation behind ⓘ. Leave a documented seam for step
     A7 (foreign jobs): a loading state and an entry that takes tool paths (`ToolpathData`) plus
     layer heights for the hero;
   - touch: one finger orbits, two zoom, double tap resets (G1's camera); inside the scrolling
     dashboard the hero must not steal vertical scrolling more than necessary — choose and explain
     the gesture rule.
2. **Full screen** (the round expand button of the reference) for "3D": the hero full screen with
   the full gestures, an essential status overlay (percentage, layer, remaining time), close
   button and back gesture; state survives rotation. Build it so that the "Live" mode (next step,
   A2b) can use the same full-screen container.
3. **Live values for every printer family** (dashboard): one or two nozzle temperatures, chamber
   temperature only when the printer has a sensor, the reference's single "Lüfter" stat shows the
   part cooling fan and the details further down show the other fans the status has (aux,
   chamber), every AMS kind with its name and trays, storage per family; values the status does
   not have show "–", never a wrong 0. Check that the percentage, the segmented bar,
   "Schicht n / m", the remaining time, temperatures, fan and filament update live during a print
   and agree with the hero. Put the per-family mapping into a pure, unit-tested class.
4. **History detail 3D**: fill A1b's picture slot of the detail screen with the job view of the
   record's snapshot (finished state, rotatable); without a snapshot keep A1b's fallback.
5. **Strings** German and English complete; explanations behind ⓘ (BRIEF 6.3).

## Tests

- Unit tests: progress mapping from status sequences (preparing → layer 1 → … → finished, pause,
  failure, a job change in the middle, a plate mismatch), the per-family value mapping with the
  recorded samples `MOCK-A1.json`, `MOCK-P1PNOAMS.json`, `MOCK-X1CMULTIAMS.json`, `MOCK-H2C.json`,
  `MOCK-P2S.json`, `MOCK-X2D.json`, `MOCK-H2D.json`
  (`/tmp/claude-0/s/909065034985/scratchpad/research/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data/`,
  through `StatusParser`; pass the directory to the app tests as a Gradle property
  `-PslicySamples=…` → system property, skip with `Assume` when it is missing, never copy the
  samples into the repository).
- Journey tests with the stand-in printer: send a job (so a record with a snapshot exists), let
  the fake printer report layers 0 → 50 % → 100 %, take screenshots of the dashboard at each (G1's
  helper draws the hero into the screenshot — the printed part must visibly grow); a foreign job →
  the state line; full screen open/close; history detail shows the 3D view.
- Extend A1b's info-box tests: add your screens/states and explanation strings to their lists;
  they must cover them.
- The rig-based tests ran: the XML reports of `*.gl.*` and of the journeys that use the GL helper
  show 0 skipped. If they skip, install what G1's report names (`apt-get install -y
  --no-install-recommends libegl1 libegl-mesa0 libgles2` or as stated there) and run them again.
- Look at every screenshot and compare the dashboard with the reference image; iterate until
  close; name the remaining differences.
- Whole app suite, lint, API check.

## Done means

All app tests pass (counts; 0 skipped in the rig tests), lint and API check clean; the report
describes the hero's data flow, the gesture rule, the seam for foreign jobs (state names, the
entry for tool paths + layer heights), the full-screen container's API for A2b, every file
changed outside the files this tree owns (with a one-line reason), the strings added, the
screenshots' paths, and what only a real phone and printer can confirm.
