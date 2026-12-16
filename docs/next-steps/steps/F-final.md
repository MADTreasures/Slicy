# Step F — the merged version 2: integration, documentation, audits

Tree: MAIN (`/home/user/Slicy`, branch `claude/brave-bell-7lvphu`). In this step you may change
every directory of the repository (also `README.md`, `THIRD_PARTY_NOTICES.md` and
`app/build.gradle.kts`), but still not `signing/`, `keystore.properties`, `local.properties`,
`dist/`. Stand-in printer: `/home/user/Slicy/.work/lan5/it.properties` (192.168.77.5). Gradle log
names start with `F-`, screenshots into `/tmp/claude-0/s/909065034985/scratchpad/agents/F/shots`.

## Starting point

The orchestrator has merged all branches into MAIN, in this order (each merge commit names its
branch; conflicts were resolved by keeping both sides — the paint, plate and model APIs are all
additive):

1. MAIN: E1 (all printer models) → E2a/E2b (plates, slice all, g-code loader) → E4 (STEP, with
   the OCCT build of step O).
2. `work/paint` (E3a/E3b, painting in the engine) into MAIN after E2b.
3. `work/net` (N1 printer families → N3 nozzle mapping → N2 camera) into the app trees at their
   control points and finally into MAIN.
4. `work/gl` (G1, the GL renderers and the GL test rig) into `work/app` (and so into `work/app2`).
5. `work/app` (A1a shell → A1b history → A3 models → A4 plates → A5a/A5b painting → A6 STEP) and
   `work/app2` (A2a dashboard 3D → A2b camera → A7 foreign jobs; branched from `work/app` after
   A1b) into MAIN.

Both engine libraries (`native/.work/build/host/libslicy.so` and
`app/src/main/jniLibs/arm64-v8a/libslicy.so`) and the profile bundle were rebuilt from the merged
sources; the prompt names their sha256. All step reports are in
`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/` — read the ones you need (A1a's
inventory of the 1.0.0 functions, A1b's info-box test lists, every report's "unverified / open"
part). Where a report and the code differ, the code is authoritative.

## Work

1. **Integration.** Build and run everything on the merged tree (commands of BRIEF section 5 with
   the MAIN paths: `-PslicyHostLib=/home/user/Slicy/native/.work/build/host`, the stand-in above,
   `-PslicySamples=/tmp/claude-0/s/909065034985/scratchpad/research/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data`,
   `-PslicyStepSamples=/home/user/Slicy/native/tests/data/step`, the GL rig as G1's report
   describes): `:printerlink:test`, `:engine:test`, `:app:testDebugUnitTest`, `:app:lintDebug`,
   `:app:assembleDebug`, `check-android-api.py`. Fix what the merge broke (duplicate strings across
   the per-step string files, two steps registering the same thing, tests of one track that the
   other track's changes invalidated) — fix the cause, never weaken a test. The rig-based tests
   ran (0 skipped in their XML reports).
2. **The functions of 1.0.0.** Walk A1a's inventory again on the merged app: every function of
   1.0.0 is reachable and works (a journey test per function, or the exact test that covers it;
   add the missing ones). Then the same for the ten requested points: each is reachable from the
   place a user would look for it, works in a journey test, and is not hidden behind a setting.
3. **Info boxes everywhere.** Run A1b's data-driven info-box tests over all screens and states of
   the merged app (extend their lists for screens no step added); find by reading every screen
   file any inline explanatory or instructional text left (also in dialogs, empty states, error
   lines, the paint mode, the camera states, the plate strip); move it behind ⓘ; German and English
   complete and consistent (one term per thing across all steps: Druckplatte/Platte,
   Druckauftrag, Düse, Filament, Spule …; informal "du"; the spelling of the existing German texts).
4. **Easy to use.** Walk the main tasks with the journey screenshots and count the taps, compared
   with 1.0.0 where the task existed: open a file → slice → send; send a second plate; check the
   running print (3D, Live); pause/stop; switch printer; add a printer; paint a colour; open a STEP
   file; send again from the history. Each screen has one obvious primary action; no dead ends; no
   button that does nothing in some state without saying why. Fix small problems; list larger ones
   with a proposal instead of redesigning.
5. **README** (German, keep its style and spelling): "Was die App kann" with the new functions;
   "Den Drucker vorbereiten" per printer family where they differ (LAN only, developer mode,
   storage medium — USB stick or microSD card — and the camera's LAN live view setting where a
   model needs it, as the step reports found them); "Datenschutz" with every port and protocol the
   app now uses (MQTT 8883, FTPS 990, camera RTSPS 322 / JPEG over TLS 6000, SSDP) and that camera
   pictures are never stored; "Grenzen": remove the five limits that were lifted (only H2D, one
   plate, no paint tools, no STEP, no camera) and keep the ones the user did not ask about
   (laser/cutting module, cutting and modifier tools, moving axes / setting temperatures by hand,
   memory and time) — plus honest new ones from the step reports (for example what only works on
   some families, jobs whose file the printer does not give out, untested rack printers);
   "Stand der Prüfung" (what was tested how, with the numbers of this step's runs; what was not);
   "Aufbau"; "Selbst bauen" (the OCCT build, times and space); "Tests" (all test properties and
   the GL rig).
6. **THIRD_PARTY_NOTICES.md** and the licence screen of the app: every component that ships in the
   APK and is new since 1.0.0 — OCCT (LGPL-2.1 with the OCCT exception) and the parts it embeds
   that O's/E4's reports name (delabella, `Standard_Strtod`, FlexLexer, the Bison exception,
   Unicode data), the profiles of all printers (part of Bambu Studio), a font if one was bundled,
   any new library; test-only components do not ship (say so where useful).
7. **Version** 2.0.0, versionCode 2 (`app/build.gradle.kts`); the about screen shows it.
8. **What changed besides the request.** List every user-visible behaviour change that is not one
   of the ten points (for example: always dark; the app opens on the Drucker tab; the history keeps
   print files on the phone) with the reason — the orchestrator tells the user.

## Checks of the build (run them, report the output)

- Permissions of the debug APK equal those of 1.0.0, or every addition has a reason (there should
  be none): `aapt2 dump permissions` / `apkanalyzer` (Android SDK in `/opt/android-sdk`).
- No network library in the APK (dependency report of `:app:releaseRuntimeClasspath`); the
  native library imports no socket functions: `llvm-readelf --dyn-syms` (NDK) on
  `app/src/main/jniLibs/arm64-v8a/libslicy.so` shows no `socket`, `connect`, `bind`, `getaddrinfo`,
  `gethostbyname`, `send*`, `recv*`.
- `check-android-api.py` on the debug APK: no API above 28 without a version check.

## Done means

All suites pass (counts per module; 0 skipped in the rig tests), lint and API check clean; the
report contains the integration fixes, the function walk (1.0.0 + the ten points, each with its
test), the info-box findings and fixes, the tap counts, the README/notice changes, the list of
behaviour changes, the build checks' output, and what only real hardware can confirm.

## Open items collected from the step reports (the orchestrator keeps this list current)

Handle each one and say in the report what you did; items marked "done" were already handled.

- **Font licence (release blocker):** step A1a bundles Montserrat SemiBold/Bold
  (`app/src/main/res/font/`). `THIRD_PARTY_NOTICES.md` and the app's licence screen need its entry
  with the full SIL Open Font License 1.1 text.
- **Unused dependency:** `material-icons-core` is unused since A1a (remove it from
  `app/build.gradle.kts` and `gradle/libs.versions.toml` unless a later step uses it).
- **GL rig:** run the app suite with the environment variable `SLICY_GL_RIG=required` (a missing
  software renderer is then a failure, not a skip). The test JVM may take up to 3 GB
  (`forkEvery = 1`); the container's OOM killer once ended a run while native code was compiled.
- **Intermittent test failure** seen in A1a: `BusyDialog` — "Can't create handler inside thread …
  slicy-engine … Looper.prepare()" (a recomposition resumed on the engine thread under the Compose
  test dispatcher). If no later step fixed it, find the cause (test harness or app) and fix it.
- **Clumping detection (since 1.0.0):** with `enable_wrapping_detection` from a project, slices for
  H2D, H2D Pro, H2S, H2C and P2S are refused ("Prime Tower is too close to clumping detection
  area"). If E2b did not fix it, list it under "Grenzen" in the README.
- **Notices:** the profiles of all 16 printer models and `printer_ids.json` (part of Bambu Studio,
  AGPL-3.0); the test resource `engine/src/test/resources/models/auto_pa_line_dual.3mf` (from Bambu
  Studio, AGPL-3.0, test only — does not ship); OCCT and its embedded parts.
- **Not measured on a phone:** start time and memory with the 16-model bundle (PC: 0.4 s instead of
  0.04 s, 121 MB instead of 33 MB); the size of the arm64 library (+17.3 MB for OCCT); GL frame
  times and shader behaviour on a phone GPU. Say so under "Stand der Prüfung".
- **Behaviour changes for item 8** found so far: a filament that the assigned nozzle cannot print
  is now a slicing error instead of a log line (E1); the printer list in the settings shows the
  nozzle variants of the selected printer model (E1); camera addresses with credentials that
  cannot be stripped safely are dropped (N3); the dual-nozzle state follows the printer's reported
  capabilities after partial status reports (N3).
- **Build-time network:** during `:app:lintDebug` the proxy refused a request to
  `repo.gradle.org` (lint's "newer version available" check). Confirm that it is build-time only
  and has no effect on the APK; mention it in the report.

- README text for the history (Verlauf), prepared by A1b and checked against the final code by its verifier:
  `/tmp/claude-0/s/909065034985/scratchpad/brief/readme-parts-A1b-verlauf.md` (three places: "Was die App kann",
  "Datenschutz", a new section "Der Verlauf"). Merge it into README.md, updated with what later steps changed in the
  history (A3's tracker fixes, A2a's 3D view of a job).
