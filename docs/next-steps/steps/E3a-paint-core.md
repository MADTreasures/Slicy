# Step E3a — painting on models in the engine: session, picking, brush, undo, display data

Tree: PAINT (`/home/user/Slicy/.work/painttree`, branch `work/paint`, started from MAIN after
step E1). You may change `native/src/`, `native/CMakeLists.txt` (only if needed), `engine/`, and
the build product `app/src/main/jniLibs/` of this tree. Do **not** change `native/patches/`,
`native/scripts/`, or anything under `/home/user/Slicy/native/.work/` (the upstream sources,
dependency prefixes and the OCCT build there are shared with MAIN, where the plate steps E2a/E2b
run at the same time; your branch is merged with theirs afterwards — keep your changes focused
and additive, new code preferably in new files such as `native/src/core/engine_paint.cpp`).

Build and test in this tree (they override BRIEF section 5):
```
P=/home/user/Slicy/.work/painttree
cd $P && SLICY_WORK_DIR=/home/user/Slicy/native/.work SLICY_BUILD_DIR=/home/user/Slicy/native/.work/build/host-paint JOBS=2 bash native/scripts/build-host.sh
cd $P && SLICY_WORK_DIR=/home/user/Slicy/native/.work SLICY_BUILD_DIR=/home/user/Slicy/native/.work/build/android-paint JOBS=2 bash native/scripts/build-android.sh
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $P E3a-<name> :engine:test -PslicyHostLib=/home/user/Slicy/native/.work/build/host-paint -PslicyResources=/home/user/Slicy/native/.work/resources -PslicyModels=/tmp/claude-0/s/909065034985/scratchpad/models --console=plain
```
(The build scripts take `SLICY_BUILD_DIR`; the upstream sources are compiled from the same paths
as in MAIN, so ccache hits.) No `:app` tests in this tree except with its own stand-in
`-PslicyLan=/home/user/Slicy/.work/lan6/it.properties`; `:app:compileDebugUnitTestKotlin` is
enough to see that the app compiles.

Read first: E1's code and report (`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/E1.json`).
Where a report and the code differ, the code is authoritative.

## Goal

"Integriere Mal-Werkzeuge für Farben, Stützen und Nahtplatzierung": the three paint tools of
Bambu Studio — colour painting (multi-material segmentation), support painting (enforcers and
blockers) and seam painting (enforcers and blockers) — work on the phone. The engine does the
geometry; the app (a later step) draws and handles touch input. `libslic3r` contains the whole
logic without GUI: `TriangleSelector` (`select_patch` with circle/sphere cursors,
`seed_fill_select_triangles`, `bucket_fill_select_triangles`, `get_facets`,
`serialize`/`deserialize`, `garbage_collect`), `FacetsAnnotation`
(`ModelVolume::mmu_segmentation_facets`, `supported_facets`, `seam_facets`), `EnforcerBlockerType`.
How the desktop uses them: `src/slic3r/GUI/Gizmos/GLGizmoPainterBase.*`, `GLGizmoFdmSupports.*`,
`GLGizmoSeam.*`, `GLGizmoMmuSegmentation.*` (read for semantics: cursor radius in mesh space,
transformations, how states map to filaments, undo granularity). The slicer already consumes the
annotations (painted project files slice correctly in 1.0.0). This step builds the core; the
fill tools, the per-kind rules and the slice proofs follow in E3b.

## Requirements

1. **Session API (additive).** Begin painting an object for one kind (colour / support / seam):
   the engine builds the selectors for the object's model parts (not modifiers or negative
   parts) from the stored annotations. End with apply (annotations written back; slice results
   invalidated) or cancel (model untouched). One session at a time; define and document which
   other engine calls end or refuse an open session (the g-code loader being added in MAIN must
   neither end nor refuse it).
2. **Picking.** A ray (origin, direction) in plate coordinates for a given copy of the object →
   the engine finds the hit itself: closest hit over all parts, front faces, an AABB tree per
   part built once per session; a cheap "what is under this ray" call (hit point, normal, part,
   current state) for the cursor/hover without painting.
3. **Strokes** with the brush (circle and sphere cursor, radius in mm), single triangle
   (pointer), and erase; the state to paint (colour: filament number 1..n, any number of project
   filaments is allowed in the engine; support and seam: enforcer or blocker). Consecutive
   samples of one stroke are connected like the desktop does (no gaps when the finger moves
   fast). The call returns quickly (it runs for every touch sample): hit point and normal, and
   whether anything changed.
4. **Display data.** After a stroke, the painted triangles per state as an indexed triangle set
   in object coordinates (the space of `object_mesh`) for the session's kind; outside a session,
   for an object, all three kinds — and `object_mesh`'s existing colour regions stay consistent
   with it. Keep updates cheap for meshes with a million triangles (only changed parts, or show by
   measurement that the simple way is fast enough).
5. **Undo/redo** inside a session, one step per stroke (finger down → up), bounded history;
   **clear** (remove all painting of this kind from the object).
6. **Persistence.** Painted data survives printer changes (E1), copies, rotation/scale; the
   scene JSON says which kinds of painting an object carries. There is no project save in the
   public API and none is to be added: prove persistence by writing a painted project in the
   test with upstream's `store_bbs_3mf`, importing it again and comparing the annotations.
7. **Kotlin `:engine`** wrappers and models (data classes only gain defaulted parameters at the
   end); **CLI** commands to drive painting from the shell (ray strokes on the command line).

## Tests

Automated in `engine/src/test`: ray hits (cube faces, misses, back faces, scaled/rotated copies,
a copy that is not the first instance); brush strokes with both cursors (painted area roughly
matches the radius; neighbouring faces untouched); a fast stroke with few samples leaves no gap;
pointer; erase; undo/redo sequences; clear; cancel leaves the model untouched; apply then a new
session sees the paint; persistence over `store_bbs_3mf` + import and over a printer change;
a large mesh (a subdivided sphere with ~1M triangles generated in the test) with timing of
stroke, hover and display-data calls (report the numbers; on the phone several times slower).

## Done means

- `:engine:test` passes (counts); host and Android builds (with the commands above) succeed.
- Additive API proof: `git -C /home/user/Slicy/.work/painttree diff $(cat /tmp/claude-0/s/909065034985/scratchpad/brief/bases/E3a) -- engine/src/main/kotlin/io/github/madtreasures/slicy/engine/NativeEngine.kt native/src/jni/slicy_jni.cpp`
  has no removed or changed line; the catalog, scene and import-info JSON of the base binary and
  the new binary for the same inputs differ only by added keys (script output in the report);
  `:app:compileDebugUnitTestKotlin` passes in this tree.
- The report documents the API precisely enough that the app agent can build the paint mode
  without reading the C++ code (functions, JSON, coordinate spaces, units, state numbering,
  session rules), the timings, and `sha256sum /home/user/Slicy/native/.work/build/host-paint/libslicy.so`
  of the final build.
