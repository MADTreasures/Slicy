# Step A5a — paint mode in the app: colours, supports, seam (brush, undo, drawing)

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). Same ownership rules, commands and
settings as step A3 (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/A3-models.md`,
sections "Ownership" and the commands; Gradle log names start with `A5a-`, screenshots into
`/tmp/claude-0/s/909065034985/scratchpad/agents/A5a/shots`, new strings into `strings_a5a.xml` in
`values/` and `values-de/`). You may change `gl/PlateView`, `gl/PlateRenderer` and add new `gl/Paint*`
files; in the shared GL files only add. Do not change `printerlink/`, `engine/`, `native/`.

Read first (where a report and the code differ, the code is authoritative), in
`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/`: the engine's paint API (`E3a.json`,
`E3b.json`: session, picking, strokes, tools, states, display data, undo/redo, the rules per kind,
coordinate spaces and units); the GL step (`G1.json`: the plate renderer in the new look, the GL
rig that draws the real renderers on the PC and the screenshot helper); this tree's earlier steps
(`A1a.json`, `A1b.json`, `A3.json`, `A4.json`).

## Goal

"Integriere Mal-Werkzeuge für Farben, Stützen und Nahtplatzierung": the user selects an object in
Dateien, enters a paint mode, and paints with a finger directly on the 3D model — filament colours,
support enforcers/blockers, seam enforcers/blockers — with undo/redo, and the result is used when
slicing. Easy and precise on a touch screen, fast on the user's phone (Snapdragon 8 class GPU) also
for dense models. This step builds the mode with the brush tools; the fill tools, the per-kind
consequences and the performance work follow in A5b.

## Work

1. **Entering and leaving**: object tools get "Malen" with the three kinds (Farbe, Stützen, Naht).
   The paint mode takes over the Dateien screen (full-width plate view, a compact tool bar in the
   new look). The bar shows the kind, the brush, erase, size, the state/colour, undo, redo, and
   "Fertig" (apply) / "Abbrechen" (cancel; asks when there are strokes); further tools and options
   (A5b) go into one overflow sheet — keep the bar uncluttered. Leaving by the back gesture asks
   like cancel. Actions that would end the engine's paint session are not reachable while painting
   (or end it cleanly, as E3 defines).
2. **Tools in this step**: brush (circle / sphere cursor; size in mm with a slider), single
   triangle, erase; colour: the project's filaments as swatches (1..n). Colour painting needs at
   least two filaments to make sense: with one filament, offer to add one (the existing filament
   screen) instead of a dead tool. Supports: enforce / block. Seam: enforce / block. Clear (all paint
   of this kind on the object, with confirmation).
3. **Touch**: one finger paints; two fingers orbit/zoom/pan (pinch, twist/drag); a stroke is one
   undo step (down → up). Show a cursor ring on the surface where the ray hits; the finger must not
   hide the spot — decide whether an offset or magnifier is needed and say why. Convert touch
   positions to rays with the plate view's camera (the same matrices as rendering; unit-test the
   unprojection), send them to the engine for every touch sample (E3 connects samples), coalesce
   samples so that the UI thread never blocks on the engine (the engine runs on its own thread; show
   the update when it arrives).
4. **Drawing the paint** (`gl/`): the painted triangles per state from E3's display data over the
   object — colours = filament colours; support enforcer/blocker and seam enforcer/blocker in the
   colours Bambu Studio uses or clear equivalents in the new palette — with a small depth offset (no
   z-fighting); updates after each stroke without re-uploading the whole object mesh. After
   "Fertig", painted objects show their colours/marks in the normal plate view (consistent with
   `object_mesh`'s colour regions).
5. **Strings** German and English complete; the paint mode's help (how to paint, how to rotate)
   behind ⓘ; classify your strings and extend A1b's info-box test lists with the paint mode.

## Tests

- Unit tests: touch → ray unprojection (against the camera's projection of known points), stroke
  coalescing, tool/state mapping to the engine API, undo/redo availability.
- Rig/journey tests with the real engine: paint a stroke across a cube face with synthesized touch
  events (Robolectric `MotionEvent`s on the plate view) and check that the engine reports painted
  triangles and that the picture shows them (GL rig screenshot); erase; undo/redo/clear/cancel leave
  the expected state; colour painting with two filaments → slice → the tool paths contain the second
  filament in the painted region; paint survives leaving and re-entering the paint mode, a printer
  change and moving the object to another plate. Screenshots of each kind with the tool bar and the
  cursor — look at them. Do not add a "save project" function (the app has none).
- The rig-based tests ran (0 skipped in their XML reports; if they skip, install what G1's report
  names and run again). Whole app suite, lint, API check.

## Done means

All app tests pass (counts; 0 skipped in the rig tests), lint and API check clean; the report
explains the gestures, the tools offered, the drawing, the strings added, every file changed that
this tree does not own (with a reason), and what only a real phone can confirm (touch precision,
GPU speed).
