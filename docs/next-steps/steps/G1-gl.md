# Step G1 — real OpenGL on the PC for tests, the neon look of the plate, the 3D view of a print job

Tree: GL (`/home/user/Slicy/.work/gltree`, branch `work/gl`). You may change
`app/src/main/kotlin/io/github/madtreasures/slicy/gl/`, `app/src/test/kotlin/io/github/madtreasures/slicy/gl/`,
and add **test** dependencies in `gradle/libs.versions.toml` / `app/build.gradle.kts`. Nothing
else: another agent rebuilds the screens (`ui/`, `core/`, resources, journey tests) in another
tree at the same time and uses `PlateView`/`RenderInput` exactly as they are now — keep their
public API source compatible (additions are fine).

Look at the reference image: `/tmp/claude-0/s/909065034985/scratchpad/brief/reference.png`.
The hero of that picture (model on a glowing plate, lower part printed, upper part wireframe,
glowing line at the current layer) is what part 3 of this step has to draw.

Commands (GL tree):
```
T=/home/user/Slicy/.work/gltree
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T G1-<name> :app:testDebugUnitTest --tests '*.gl.*' -PslicyHostLib=/home/user/Slicy/.work/hostlib/current --console=plain
```

## Part 1 — a GL test rig: the real renderers draw on this PC

Today nothing here can show what the OpenGL code draws: under Robolectric the GL calls go
nowhere, the shaders are only syntax-checked with glslangValidator. Build a rig, test code
only, that runs the production renderer classes unchanged against a real OpenGL ES 3
implementation in software and returns the picture:

- Suggested route: LWJGL (bindings for EGL and OpenGL ES, from Maven Central, test scope only)
  on top of Mesa's software renderer (llvmpipe; `apt-get install` the EGL/GLES Mesa packages;
  surfaceless EGL platform with a pbuffer, `LIBGL_ALWAYS_SOFTWARE=1`), and Robolectric shadows
  for `android.opengl.GLES20/GLES30/…` (and whatever else the renderers call) that forward to
  LWJGL, so that the production code — which calls `android.opengl.*` statically — reaches a
  real context. If that route fails, find another one that keeps the production code as it
  runs on the phone (an indirection layer inside the production GL code is the last resort and
  needs a good reason).
- A helper along the lines of `GlRig.draw(width, height) { renderer }` → bitmap/PNG, driving
  `onSurfaceCreated/onSurfaceChanged/onDrawFrame` of a `GLSurfaceView.Renderer` on a thread
  with the context current; MSAA if the software renderer offers it.
- A helper for the journey tests of the other tree (they will call it after the merge): given
  a view tree, find our GL views, draw each with the rig using its current input and camera,
  and return the pictures with their positions so that a screenshot can show the 3D content
  where the blank GL surface is. (You cannot edit the journey tests; write and test the helper
  in `app/src/test/.../gl/` against a `PlateView` you create yourself.)
- Rig-based tests are skipped with a clear message (JUnit `Assume`) on machines without the
  native GL libraries; the rest of the suite must not depend on them. Say in your report which
  packages you installed.
- Shader compile/link errors, GL errors after each frame (`glGetError`) and incomplete
  framebuffers must fail the tests.

## Part 2 — the plate view in the look of version 2

`PlateView`/`PlateRenderer` (the workspace's 3D view: plate, objects in their filament
colours, selection, drag, nozzle areas, exclude areas, prime tower box, tool path preview with
layers/roles/filament colours) get the dark neon look of BRIEF 6.2: a dark glass plate with a
fine grid and a glowing gradient edge (purple → blue → cyan), a transparent/dark background
that lets a soft radial glow show, better shading of the objects (the user's phone has a fast
GPU: 4x MSAA, rim light, a soft contact shadow or ground glow are welcome; keep one draw pass
per object and static buffers), selection as a cyan glow outline, overlays restyled. Every
existing function of the view keeps working (picking, dragging, orbit/zoom, camera memory,
tool paths with hidden roles and visible layers, the "outside the plate" colouring, failure
callback). The plate geometry must work for every bed size (180 × 180 to 350 × 320 mm and
whatever else arrives through `Bed`), with one or two nozzle areas.

## Part 3 — the 3D view of a print job ("hero")

New classes in `gl/` (suggested names `JobScene`, `JobView`, `JobRenderer`):

- **Input** (immutable): the bed; a list of meshes (positions, triangle indices, 4×4 matrix
  into plate coordinates, colour); optionally tool paths (`ToolpathData`) for jobs of which no
  mesh is known; the print heights of the layers (`FloatArray`) if known and the total height.
- **Progress**: a height in mm up to which the job is printed, or "nothing yet", or "finished".
  Changes animate smoothly (a layer change glides, it does not jump). A helper maps the
  printer's layer number (1-based) and total layer count to the height, using the layer
  heights when present, else proportionally.
- **Look** (the reference image): printed part solid, shaded with a cool cyan → blue → purple
  gradient and fine horizontal layer lines; the part above the progress height as a glowing
  cyan wireframe with a very faint translucent body, so that the shape stays readable — for
  dense meshes not every triangle edge but the characteristic edges (crease angle, borders,
  with a cap on the number of lines; computed off the GL thread); a bright glowing line where
  the progress plane cuts the model, with a soft horizontal light streak; the neon plate of
  part 2 underneath; soft purple/blue glow behind the model. With tool paths instead of
  meshes: printed layers as lines in the gradient, coming layers dim.
- **Camera**: frames the objects (not the whole plate) in a three-quarter view like the
  reference; one finger orbits, two fingers zoom/shift, double tap resets; works in any size
  and in landscape (full screen). Render on demand; no continuous animation while nothing
  changes; nothing runs while the view is not visible.
- **Robustness**: meshes with a million triangles and more; several objects; empty scene (just
  the plate); context loss; failure callback like `PlateView`.

## Tests and pictures

- Unit tests for the pure logic (edge extraction, layer → height mapping, camera framing,
  geometry of the plate).
- Rig pictures written to `/tmp/claude-0/s/909065034985/scratchpad/agents/G1/shots/`: the
  workspace plate with objects (small bed and H2D bed, selection, an object outside, tool path
  preview) and the hero at 0 %, 35 %, 68 % and 100 % with a low-poly model (generate one in
  test code, something with character like a faceted figure — not a cube) and with a dense
  smooth model, plus the tool-path variant. Portrait phone proportions (e.g. 1080 × 1100 for
  the hero). **Look at your pictures and iterate** until the hero is close to the reference in
  mood, colours and readability; say honestly what still differs.
- Automated assertions on the pictures where they are meaningful (not blank, the plate edge
  glows where expected, printed and unprinted part differ, GL error free).
- The existing gl tests (`BedGeometryTest`, `CameraTest`, `ShadersTest`) keep passing or are
  adapted with reason; the shader check with glslangValidator covers the new shaders.

## Done means

`:app:testDebugUnitTest --tests '*.gl.*'` passes (counts), and the whole app suite still
passes in this tree; pictures exist and you have compared them with the reference; the public
API of the new view and of the two test helpers is listed in your report with one line each.
