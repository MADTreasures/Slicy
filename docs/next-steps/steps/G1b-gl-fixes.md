# Step G1b — three defects the verification of step G1 found in the 3D views

Tree: GL (`/home/user/Slicy/.work/gltree`, branch `work/gl`). Step G1 is committed there as
`748a46e` ("GL: neon plate view, job progress view and an OpenGL test rig"). Read its report
first: `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/G1.json` (the implementation summary,
the 18 review findings with their resolutions, and the verifier's three new findings V1-1, V1-2,
V1-3 under `rounds[0].leftover`, each with evidence and a suggestion). The spec of G1 is
`/tmp/claude-0/s/909065034985/scratchpad/brief/steps/G1-gl.md`; everything it asks for stays true.

You may change `app/src/main/kotlin/io/github/madtreasures/slicy/gl/` and
`app/src/test/kotlin/io/github/madtreasures/slicy/gl/`. Nothing else. Keep the public API of
`PlateView`, `RenderInput`, `JobView`, `JobScene` and the test helpers source compatible
(additions are fine): another tree already builds screens on them.

Commands (GL tree; `SLICY_GL_RIG=required` makes a missing software renderer a failure instead
of a skip — always set it):
```
T=/home/user/Slicy/.work/gltree
SLICY_GL_RIG=required bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T G1b-<name> :app:testDebugUnitTest --tests '*.gl.*' -PslicyHostLib=/home/user/Slicy/.work/hostlib/current -PslicyShots=/tmp/claude-0/s/909065034985/scratchpad/agents/G1b/shots --console=plain
```
Machine note: several other steps build native code on this 4-core machine at the same time.
The container's OOM killer once ended a full app test run (exit 137). If that happens, wait a
minute and run again; do not lower the test JVM's heap to get around it.

## 1. No error of the background work may reach a thread's uncaught handler (V1-1)

- `JobView.work`: an error other than `OutOfMemoryError` thrown by the retry without wires must
  be handled like any other failure (logged with `Log.e`, reported once through `onFailure`, the
  plate shown). Prefer one loop over the attempts (with wires, without wires, plate only) with a
  single handler over nested catch blocks.
- The shared background executor (`Background.run`, `PlateView.kt`) must catch and log any
  `Throwable` a task throws, so that a mistake in any task (plate outline, job geometry, a
  future one) can never end the process through the `slicy-3d` thread's uncaught handler.
- Tests: `wires = true` throws `OutOfMemoryError` and `wires = false` throws
  `IllegalStateException` → `onFailure` exactly once, the plate is shown, nothing uncaught on any
  thread (install a recording uncaught-exception handler); a task given to `Background.run` that
  throws → logged, nothing uncaught, the next task still runs.

## 2. The crease search must not be quadratic in a vertex's valence (V1-2)

- Find the side opposite to a side in O(1) or O(log V) (for example: hash the undirected edge
  `(min, max)` to its sides, as `lines()` already does, or sort the sides leaving each vertex by
  their end vertex and binary-search). Keep the results identical for the meshes the existing
  tests use (the wireframe line counts the tests and pictures print today must not change
  unless the change is a fix you explain).
- Tests: a cone of 40,000 segments (80,000 triangles, apex and base centre of valence 40,000)
  and a fan-triangulated disc with 100,000 boundary vertices finish `MeshEdges.wireframe` within
  1.5 s each on this machine (measure; print the time; the old code takes about 15 s for the
  cone), and their wireframes contain the cone's base rim / the disc's border.

## 3. Duplicated triangles and the line cap (V1-3)

- `weld()` drops exact duplicate triangles (the same three corners, in any order and either
  orientation — key on the sorted corner triple, as `reduced()` does), so that a surface stored
  twice gets its real dihedral angles.
- When `WIRE_LINES` is reached, the edges of the boundary angle are thinned evenly over the
  whole mesh (for example every k-th edge in a spatial order, or a stable hash order), not taken
  in triangle index order; the sharper edges above the boundary angle are all kept as today.
- Tests: a sphere stored twice gives the same wireframe as the sphere; an array of 30 × 30
  separate boxes (10,800 right-angle edges) gets lines on every row and column of the array
  (count the boxes with at least one line: all 900, or explain the bound you prove instead);
  a picture of the 30 × 30 boxes in `shots/` that you look at.

## 4. Cancel the plate view's outline work when the view leaves the screen

`PlateView`'s background work for the selection outline is not dropped when the view is
detached (G1 report, open issues). Do it the way `JobView` does (bump the serial on detach,
queue nothing while detached, take the work up again on attach if needed). Test it like
`ViewsTest.aViewThatLeavesTheScreenDropsItsWorkAndTakesItUpWhenItComesBack`.

## Done means

All four items with tests that fail on the code of `748a46e` (run the new tests once against
that code in a scratch copy and say which fail and how); `:app:testDebugUnitTest --tests
'*.gl.*'` with `SLICY_GL_RIG=required` passes with 0 skipped (counts); the whole app suite in
this tree passes once (stand-in printer `-PslicyLan=/home/user/Slicy/.work/lan3/it.properties`;
counts); the hero and plate pictures are unchanged in look (compare a few with those in
`/tmp/claude-0/s/909065034985/scratchpad/agents/G1-verify/shots2/` and say what differs).
