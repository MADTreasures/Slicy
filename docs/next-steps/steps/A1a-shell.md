# Step A1a — new look, new structure (tabs), info boxes: the shell of version 2

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). You may change `app/` except
`app/src/main/kotlin/.../gl/` and `app/src/test/.../gl/` (another agent restyles the OpenGL
views in parallel; use `PlateView` exactly as it is), and except the build products
`app/src/main/assets/engine-resources.zip*` and `app/src/main/jniLibs/`. Do not change
`printerlink/` or `engine/` (other agents extend them in parallel; use their APIs as they are
at this commit).

Look at the reference image first: `/tmp/claude-0/s/909065034985/scratchpad/brief/reference.png`.
BRIEF sections 6.1–6.3 are the specification of structure, look and info boxes.

## Goal

The app gets the structure and the look of the reference image, while **every function of
version 1.0.0 stays available and working**. This step builds the design system, the tab
shell, the dashboard layout and moves the existing screens into the new structure. Later steps
add: the real 3D hero and camera in the dashboard, the history's 3D detail, more printer
models, plates, painting, STEP. Leave clean seams for them, no fake functions.

## Work

1. **Inventory first.** Read the whole existing UI (`ui/*.kt`, `MainActivity`, `core/*`
   as far as the UI uses it), `res/values*/strings.xml` and the journey tests. Write a
   checklist of every user-facing function of 1.0.0 (each button, dialog, setting, state
   message, permission prompt, intent) to
   `/tmp/claude-0/s/909065034985/scratchpad/agents/A1a/inventory.md`. At the end, the same
   file says where each function lives now. Reviewers will check it against the old code.
2. **Design system** (`ui/Theme.kt`, `ui/Common.kt` and new files as needed): the dark neon
   theme of BRIEF 6.2 (always dark; remove the dependence on the system's light/dark mode
   cleanly, including `values-night`, status/navigation bar colours and the splash/window
   background), typography with big bold numerals, building blocks: glow surfaces/cards, pill
   buttons (primary cyan, secondary dark, danger), the pill toggle, stat tiles, the segmented
   gradient progress bar, list rows, section titles, dialogs/sheets in the new look, the
   bottom navigation bar with the four tabs and the glowing active indicator, the top bar of
   the dashboard. Line icons as `ImageVector`s where the core icon set has none (layers logo,
   cube, camera, nozzle, heated bed, fan, spool, expand, printer, folder, history clock,
   person, info). A bundled font is allowed if it clearly brings the look closer to the
   reference: an OFL-licensed family from Google Fonts, downloaded at build time by you (not at
   run time!) from `fonts.googleapis.com`/`fonts.gstatic.com` as TTF into `app/src/main/res/font/`
   — three or four weights at most; report name, version, licence and file sizes so that the
   notices can be updated. No downloadable-fonts provider, no network access at run time.
3. **Info boxes** (BRIEF 6.3): the reusable ⓘ component, and a first complete pass: every
   static explanation or operating hint of the existing screens goes behind a ⓘ next to the
   thing it explains (screen-level help in the top bar, e.g. "Drucker verbinden" with the LAN
   mode / developer mode / access code / storage instructions). Dynamic warnings and errors
   stay visible as one short line with their explanation behind ⓘ. Keep the texts (move, do
   not rewrite, unless a text has to be split into a short line plus an explanation). German
   and English complete.
4. **Shell.** Four tabs (Drucker, Dateien, Verlauf, Profil) with the existing `Navigator`
   idea (sub-screens above the tabs, back handling, state survives configuration changes as
   before). Start tab: Drucker if a printer is set up, else Dateien? — decide for the simplest
   behaviour and say why. Opening a file from another app ("open with", share) leads to
   Dateien with the import dialog as before.
5. **Drucker tab** (dashboard) as the reference shows it, fed by the existing
   `PrinterRepository` state: top bar (logo, active printer with dropdown to switch/add,
   connection dot, gear → printer settings with all functions of the old printer screen:
   search, add by hand, edit, remove, certificate dialog, link problems), the "3D | Live"
   toggle, the hero area, state line with dot, job name, remaining time, big percentage,
   segmented progress bar, "Schicht n / m", filament in use (if the status tells), three
   stats (nozzle — both nozzles on dual-nozzle printers —, bed, fan: show "–" where the
   current status model has no value yet), Pausieren/Fortsetzen and Stopp with the existing
   confirmation. Below, scrolling: filaments in the printer, printer messages (HMS), storage,
   and whatever else the old screen showed. Sensible states for: no printer set up (inviting
   empty state leading to the setup), connecting, offline with problem, idle, preparing,
   printing, paused, finished, failed. **Hero in this step:** the real 3D view of the job and the
   camera picture arrive in a later step (they need work that other agents are doing right
   now). Build the toggle and both hero slots with a small API (`hero3d: @Composable () -> Unit`,
   `heroLive: @Composable () -> Unit`, a full-screen request) and put honest interim content
   into them: the glowing empty plate drawn with Compose Canvas for "3D", a neutral camera
   state for "Live". No fake model, no fake camera picture, nothing that pretends to work.
6. **Dateien tab**: the workspace with everything it could do (add files, plate view, object
   tools, set-up summary leading to the profile screens, slice with progress and cancel,
   layer preview, send, export), in the new look. The `PlateView` stays as is.
7. **Profil tab**: entries for printer model/nozzle/plate (Machine), filaments, process
   settings, about/licences — the existing screens, restyled. 
8. **Verlauf tab**: in this step only the tab with an honest empty state (the history store
   comes in the next step).
9. **Tests.** Update the journey tests to the new structure without losing coverage: every
   function the old journeys exercised is still exercised (opening files incl. project import
   options, object tools, settings, slicing, preview, export, printer search/add/certificate,
   send with filament mapping, pause/resume/stop, about). Add screenshots of every tab and
   important states (`Screens.capture`), look at them, and compare the dashboard with the
   reference image: iterate until structure, proportions, colours and typography are close.
   Phone-sized screenshots (e.g. 1080×2400 px at 420–480 dpi, or what the existing tests use)
   — say what you used. Unit-test the pure logic you add.
10. **Checks.** `:app:testDebugUnitTest` (whole suite), `:app:lintDebug` (0 errors, no new
    warnings), `:app:assembleDebug`, `scripts/check-android-api.py` on the debug APK.

## Done means

All app tests pass (counts); lint clean; the inventory file shows every 1.0.0 function with
its new place; no explanatory text is visible without tapping a ⓘ (list the strings you moved
and any you deliberately left visible, with the reason); dashboard screenshots resemble the
reference (name the remaining differences honestly); report the paths of the final
screenshots.
