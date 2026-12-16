# Step A3 — every Bambu Lab printer model in the app (no H2D restriction any more)

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). You may change `app/` except
the build products `app/src/main/assets/engine-resources.zip*` and `app/src/main/jniLibs/`. Do
not change `printerlink/`, `engine/`, `native/` (finished steps; use their APIs; describe defects
in them precisely in your report instead of patching).

**Ownership while two app trees run in parallel.** The APP2 tree works at the same time on the
dashboard (Drucker tab: `ui/Dashboard*`, the hero, the camera, `gl/Job*`). Do not edit those
files; the dashboard shows printer names through `modelName()`/`PrinterStore`, which you own.
This tree owns the workspace, profile/settings, printer settings (`ui/PrinterScreens.kt`), the
send flow (`ui/SendScreen.kt`, `core/PrinterRepository.kt`, `core/PrinterSync.kt`),
`core/EngineRepository.kt`, `core/PrinterStore.kt`, `core/Prefs.kt`, the history and its screens,
`gl/PlateView`/`gl/PlateRenderer`. Shared files (`gl/Shaders.kt`, `gl/Camera.kt`, `gl/Palette.kt`,
`journey/Journey.kt`, the journeys' fake printer, `app/build.gradle.kts`): only add. New strings
go into `app/src/main/res/values/strings_a3.xml` and `app/src/main/res/values-de/strings_a3.xml`;
changing the text of existing strings in `strings.xml` is fine where this task asks for it.

What this tree contains (read the reports first; where a report and the code differ, the code
is authoritative): A1a (look, structure) and A1b (history, info-box tests) —
`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/A1a.json`, `reports/A1b.json`, the
inventory `/tmp/claude-0/s/909065034985/scratchpad/agents/A1a/inventory.md`; the engine for all 16
models (E1) — `reports/E1.json`, especially `notes_for_next` (printer models in the catalog,
`selectPrinter(model, nozzle)`, `setNozzleCount`, the rules of a printer change); `:printerlink`
for all printer families (N1) and the nozzle mapping for rack printers (N3) — `reports/N1.json`,
`reports/N3.json`.

The orchestrator's prompt lists what is merged and the host library to use. Commands:
```
T=/home/user/Slicy/.work/apptree
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T A3-<name> :app:testDebugUnitTest -PslicyHostLib=<from the prompt> -PslicyLan=/home/user/Slicy/.work/lan2/it.properties -PslicySamples=/tmp/claude-0/s/909065034985/scratchpad/research/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data -PslicyShots=/tmp/claude-0/s/909065034985/scratchpad/agents/A3/shots -PslicySampleProject=/home/user/Slicy/.work/sample/flowrate-test-pass1.3mf --console=plain
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T A3-<name> :app:assembleDebug :app:lintDebug --console=plain
ANDROID_HOME=/opt/android-sdk python3 $T/scripts/check-android-api.py $T/app/build/outputs/apk/debug/app-debug.apk
```
`-PslicySamples` does not exist yet: pass it from `app/build.gradle.kts` to the tests as a system
property (like the other `slicy*` properties), skip with `Assume` when missing, never copy the
samples into the repository. First check that the engine bundle in this tree's assets has all
models (`cat app/src/main/assets/engine-resources.zip.version` must print the version the prompt
names, and a test sees 16 `catalog.printerModels`); if not, stop and report.

## Goal

"Hebe die Beschränkung auf den H2D auf und unterstütze weitere Druckermodelle." Version 1 knew
only the H2D (`ui/PrinterScreens.kt`: `SUPPORTED_MODEL = "O1D"` and the warning
`form_other_model`; `core/PrinterStore.kt`: `modelName()` knows only "O1D"; `core/PrinterSync.kt`
and `ui/SendScreen.kt` assume the H2D's two nozzles in places; texts name the H2D, its two nozzles
and its USB stick). In version 2 the user can prepare jobs for, connect to and print on every
Bambu Lab model that the engine profiles and `:printerlink` know — simply and clearly.

## Work

1. **Model choice in Profil.** Where the profile shows printer / nozzle / plate type: choose the
   printer model from `catalog.printerModels` (grouped by series, each row with the short name
   and the essentials: bed size, one/two nozzles or nozzle rack), then the nozzle size of that
   model (default 0.4; skip the question when there is only one), then everything else as before
   (plate type follows the model's `bedTypes`; nozzle volume type per extruder where the model
   offers a choice). Selecting calls `selectPrinter(model, nozzle)`; afterwards catalog, scene,
   filament list and process are re-read from the engine (names change with the printer — see
   E1's notes). Make the consequences visible in the normal UI: objects that the engine moved or
   put beside the plate show up as objects outside do today; a replaced material shows its new
   name.
2. **Nozzle racks** (H2C, H3C, P3C): a setting for the number of hotends the rack holds
   (`setNozzleCount`, 1..slots) and the hotend kind where it can be chosen. The engine keeps
   neither across restarts: persist them per model in the app and apply them again at start.
3. **Persistence of the profile across restarts** (`core/Prefs`, `EngineRepository`): model,
   nozzle, process, filaments, bed type, nozzle kinds and rack counts are restored at start like
   the H2D set-up was in 1.0.0. Saved names that no longer fit (another printer, an older bundle)
   never block the start: fall back to the engine's defaults for that printer and say so in one
   short line (explanation behind ⓘ).
4. **Printer set-up without the H2D restriction** (gear → printers): remove `SUPPORTED_MODEL` and
   the "other model" warning; the search list, the add/edit form and the printer rows show the
   model names of every family (`PrinterModels.displayName` and friends — replace the app's own
   `modelName()` or let it delegate; the dashboard uses it too). A model code that `:printerlink`
   does not know: allowed, with one short warning line ("unbekanntes Modell") and the explanation
   behind ⓘ. Printers saved by version 1.0.0 keep working.
5. **Profile and connected printer.** When the active printer is of another model than the
   profile (or has other nozzle sizes), Dateien and the send screen show one short line with an
   action "Profil auf <Modell> umstellen" (one tap; nozzle size from the printer's status when
   known) — the explanation behind ⓘ. Never switch the profile silently (it changes the project).
   When the user sets up their first printer and the profile is still the untouched default, offer
   the switch right there. `PrinterSync` (taking over filaments and nozzles from the printer) works
   for every family: AMS, AMS lite, AMS HT, external spool(s), racks (`rackSpools`), one-nozzle
   printers, the X2D whose main nozzle is the left one (E1's notes on the main extruder), with
   `catalog.printerModelById`.
6. **Sending to every family** (`ui/SendScreen.kt`, `core/PrinterRepository.kt`): use the new
   `PrintJob.startCommand(..., printer = session.capabilities, ...)` overload; the filament mapping
   UI fits the printer (no left/right on one-nozzle printers; AMS kinds and the external spool named
   as the printer calls them); the options before the print are those the capabilities offer
   (calibrations, nozzle offset only where it exists); the model and nozzle checks name the real
   models and use model ids (`SliceResult.printerModel`). "Erneut senden" of the history uses the
   same rules. Printers that need the nozzle mapping before a start (N3's capability flag — the
   rack printers): the mapping needs per-plate data of the engine that arrives with the plates step
   (A4 integrates it); in this step sending to them stays disabled with one short line and the
   reason behind ⓘ — do not send them a job without the mapping.
7. **Texts that still state the 1.0.0 limits**: sweep `values/strings.xml` and
   `values-de/strings.xml` for "H2D", "USB", "beide/zwei Düsen", "links/rechts" and similar; make
   each text model-neutral or per family (storage from the capabilities: "USB-Stick" vs
   "microSD-Karte"; the printer help per family, including where the LAN mode / developer mode and
   the LAN live view are switched on). Do not change the texts of the dashboard's own new strings
   (APP2) — list any you think need a change. Report every changed string with old and new text.
8. **Strings** German and English complete; every new explanation behind ⓘ; classify every string
   you add (label / value / state / short warning / explanation behind ⓘ) and extend A1b's
   info-box test lists with your screens and explanation strings.

## Tests

- Unit tests: `PrinterSync` with the recorded status samples of several families (`MOCK-A1.json`,
  `MOCK-P1PNOAMS.json`, `MOCK-X1CMULTIAMS.json`, `MOCK-H2C.json`, `MOCK-P2S.json`, `MOCK-X2D.json`,
  `MOCK-H2D.json` through `StatusParser`); the send-rule logic (model mismatch by id, nozzle sizes,
  filament sources, options per capabilities, rack printers blocked); the persistence/fallback of
  the profile.
- Journey tests (Robolectric with the stand-in printer): (a) choose an A1 mini in Profil with a
  cube on the plate, slice, check the result names the A1 mini and the bed is 180 mm; (b) set up a
  printer that announces itself as another model than the profile (make the fake printer's status
  and version report say so — additively), see the "Profil umstellen" line, switch, slice, send,
  and check the start command that reached the broker has that family's fields (url form, ams
  mapping, plate parameter, options); (c) a printer saved by version 1.0.0 still loads and sends
  like before (the H2D command unchanged); (d) "Erneut senden" from the history to a printer of
  another family follows the same rules. Screenshots of the model choice, the switch line and the
  send screen for a one-nozzle printer — look at them.
- All existing tests stay green (whole app suite incl. A1b's info-box tests), lint clean, API check
  clean.

## Done means

All app tests pass (counts), lint and API check clean; the report lists what changed per screen,
the persistence rules, the strings added (with role) and changed (old/new), every file changed
that this tree does not own (with a reason), and what only real printers of the other families can
confirm.
