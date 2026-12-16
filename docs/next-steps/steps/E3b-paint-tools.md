# Step E3b — painting in the engine: fill tools, the rules of each kind, proof by slicing

Tree: PAINT (`/home/user/Slicy/.work/painttree`, branch `work/paint`) — same rules, commands and
limits as step E3a (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/E3a-paint-core.md`,
section "Build and test in this tree"; Gradle log names start with `E3b-`). Step E3a is committed
in this tree — read its code and report (`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/E3a.json`)
first. Where a report and the code differ, the code is authoritative.

## Requirements

1. **Fill and range tools** — everything `TriangleSelector` and the desktop offer per kind, on
   the E3a session and stroke API: smart fill (`seed_fill_select_triangles`, with the angle),
   bucket fill (`bucket_fill_select_triangles`, colour), height range, gap fill — where the
   desktop offers them for that kind (check `GLGizmoPainterBase`, `GLGizmoMmuSegmentation`,
   `GLGizmoFdmSupports`, `GLGizmoSeam`); leave a tool out only for a hard reason and name it.
   Options: supports "only on overhangs steeper than x°" (the desktop's overhang highlighting /
   restriction), smart-fill angle, the colour of the bucket. All with undo/redo as one step.
2. **Rules of each kind as Bambu Studio has them at this tag:**
   - colour: states refer to project filaments (1-based); when filaments are removed or
     reordered the painting is remapped or cleaned the way upstream does
     (`remap_filament_states` and its callers); the engine allows colour sessions with any
     number of filaments (that the app requires two is an app rule);
   - supports: enforcers only have an effect when supports are on. The desktop reports this
     through `Print::validate`'s warning ("Support enforcers are used but support is not
     enabled" — `Print.cpp` around line 1745), and its one-click fix is commented out in
     `Plater.cpp`. Expose the state ("enforcers exist but supports are off / not in a manual
     type") in the scene or the slice result, and a one-call fix (enable supports with
     `support_type` normal(manual) or tree(manual) — decide with reason) that the app offers as
     "Stützen einschalten";
   - seam: painted seam enforcers/blockers and the seam position setting (how they interact);
   - copies share the painting of their object; modifiers/negative parts are not painted.
3. **Proof by slicing** (all three kinds): a painted colour region produces tool paths of that
   filament there; a support enforcer under one arm of `tshape.stl` (the underside, with the
   manual support type) produces support under that arm only, and without the enforcer there is
   none; a seam enforcer moves the seam to the painted area and a seam blocker moves it away —
   compare seam positions in the g-code with and without.

## Tests

Automated in `engine/src/test`: smart fill on a cube face stops at the edges and respects the
angle; bucket fill; height range; gap fill (colour and support); "only overhangs" at 45° and 60°
on a part with overhangs; filament remapping when a filament is removed and when two are swapped;
the supports-off state and its fix; the three slice proofs of requirement 3; everything of E3a
still green.

## Done means

- `:engine:test` passes (counts); host and Android builds succeed.
- Additive API proof as in E3a, against `$(cat /tmp/claude-0/s/909065034985/scratchpad/brief/bases/E3b)`.
- The report documents the new calls and states precisely (the app's paint step builds on it),
  lists which desktop paint features are not included (e.g. the clipping plane/section view,
  fuzzy skin painting — not asked for) with the reason, and gives
  `sha256sum /home/user/Slicy/native/.work/build/host-paint/libslicy.so`.
