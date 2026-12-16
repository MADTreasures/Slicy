# Orchestration state (my own notes; update after every control point)

## Set-up
- Brief for agents: /tmp/claude-0/s/909065034985/scratchpad/brief/BRIEF.md ; step specs in brief/steps/
- Step workflow script (implement -> 2 reviews -> fix -> verify, max 2 rounds):
  /tmp/claude-0/s/909065034985/scratchpad/brief/slicy-step.js  (launch with Workflow{scriptPath, args:{step,tree,spec,scope,extra,readFocus,runFocus}})
- Trees: MAIN /home/user/Slicy (claude/brave-bell-7lvphu) native+engine;
  APP /home/user/Slicy/.work/apptree (work/app) app UI; NET /home/user/Slicy/.work/nettree (work/net) printerlink;
  GL /home/user/Slicy/.work/gltree (work/gl) app gl/ (to be created when G1 starts)
- Host engine snapshot for app tests: /home/user/Slicy/.work/hostlib/current -> v1 (state of bb990ff)
- LAN stand-in running (192.168.77.1:8883/990), config /home/user/Slicy/.work/lan/it.properties
- Agents never commit; I commit per step after my own checks, merge work/* into main at control points, push main.

## Steps — PLAN v3 (current, 08:40 on Dec 16; replaces the plans below in the status log)
Specs: brief/steps/<step>.md. Every launch: args {step, tree, spec, scope, extra, readFocus, runFocus, base};
write brief/bases/<step> = tree HEAD at launch; extra = precondition block (merged commits, hostlib + sha256,
bundle version, stand-in). Save the result to brief/reports/<step>.json.

| Track | Tree (stand-in) | Steps in order |
|---|---|---|
| MAIN  | /home/user/Slicy (lan5 .5)              | E1 (review running) -> [CP-E1] -> E2a -> E2b -> E4 (needs O) |
| O     | MAIN, own files                         | O (review running); E4 builds on it |
| PAINT | .work/painttree work/paint (lan6 .6)    | from MAIN after CP-E1: E3a -> E3b; merge into MAIN after E2b |
| NET   | .work/nettree work/net (lan .1)         | N1 (review running) -> N3 nozzle mapping -> N2 camera |
| GL    | .work/gltree work/gl (lan3 .3)          | G1 (implementing) -> merge into APP |
| APP   | .work/apptree work/app (lan2 .2)        | A1a (review running) -> [CP-APP] -> A1b -> A3 -> A4 (needs E2b+N3) -> A5a -> A5b (need E3 in MAIN + G1) -> A6 (needs E4) |
| APP2  | .work/app2tree work/app2 (lan4 .4)      | branch from APP after A1b -> A2a (G1, N1, A1b) -> A2b (N2) -> A7 (E2b loader) |
| FINAL | MAIN (lan5)                             | merge all -> F (integration, README, notices, audits) -> final multi-lens review -> libs, 2.0.0, signed APK |

CP-E1 (after E1 is committed): build scripts: BUILD="${SLICY_BUILD_DIR:-<old default>}" and pass
-DSLICY_BBS_DIR="$WORK/src/BambuStudio" to cmake in build-host.sh AND build-android.sh (CMakeLists defaults
SLICY_BBS_DIR to <tree>/native/.work/src/BambuStudio, which does not exist in the PAINT tree); un-skip + commit
engine-resources.zip(.version) (E1 bundle); push; hostlib snapshot e1; create PAINT tree from MAIN; launch E2a + E3a.
CP-APP (after A1a, G1, N1 are reviewed and committed): merge main@E1 (with bundle) + net@N1 + gl@G1 into work/app;
hostlib e1; run the app suite myself; launch A1b. After A1b: create APP2 from work/app; launch A2a and A3.
Host libs: .work/hostlib/<name> via tools/hostlib-snapshot.sh <name> (current -> v1 = bb990ff).
Merge points for the app trees: hostlib e2b + net@N3 before A4; main@E3b (paint merged) before A5a;
hostlib e4 before A6; net@N2 before A2b; hostlib e2b before A7.

## Steps (old plan v1, superseded)
Track X (MAIN): E1 models -> E2 plates -> E3 paint -> E5 gcode-file preview -> E4 STEP (needs O)
Track O (MAIN, own files): OCCT static libs host+android
Track N (NET): N1 printers/status/start/ftp -> N2 camera
Track A (APP): A1a shell/theme/info -> A1b info audit + history -> A2 dashboard hero+camera (needs G1,N2)
  -> A3 models UI (needs E1) -> A4 plates UI (needs E2) -> A5 paint UI (needs E3, G) -> A6 STEP + foreign job preview (needs E4,E5)
Track G (GL): G1 GL test rig (LWJGL+Mesa) + neon plate look + job progress renderer
Final: review workflow(s), README/notices, rebuild both libs, signed APK (versionCode 2 / 2.0.0), push, deliver.

## Status log
- 2026-12-15 23:20 launched: E1 (w1gbkwl4f / wf_f325dec4-541), O (w5h7pc76s / wf_06ce7239-33b),
  N1 (wm6706z5w / wf_d996ed4f-934), A1a (ww3yi62uu / wf_cdb111b9-d74)
- 23:21 launched G1 (wkp7wob48 / wf_6aa67a1f-452) in GL tree (created /home/user/Slicy/.work/gltree, branch work/gl)
- Specs written and ready to launch: N2-camera (after N1), E2-plates (after E1), E3-paint (after E2),
  E4-step (after E3 + O), A1b-history (after A1a). To write after reports: A2 (dashboard hero+camera; needs G1+N2+A1b),
  A3 models UI, A4 plates UI, A5 paint UI, A6 STEP + foreign-job preview.
- After each workflow: save its result JSON to brief/reports/<step>.json (later specs refer to these),
  run the suites myself, look at screenshots, commit in that tree, merge work/* -> main when sensible, push main.
- Workflow transcripts: /root/.claude/projects/-home-user-Slicy/8af17347-1f3c-574b-9006-a11756abfc9b/subagents/workflows/<runId>/journal.jsonl
- A Stop hook of the environment demands: no uncommitted changes in MAIN when I stop -> commit + push.
  Protocol: `bash /tmp/claude-0/s/909065034985/scratchpad/tools/checkpoint.sh /home/user/Slicy "WIP: …" push` before every stop
  (agents' in-progress files in MAIN get committed as WIP snapshots). Reviewers therefore diff against the step's base commit:
  brief/bases/<step> (BRIEF explains it; slicy-step.js now takes args.base). ALWAYS pass `base` (tree HEAD at step start) and
  write brief/bases/<step> when launching a step.
- app/src/main/jniLibs/arm64-v8a/libslicy.so is marked skip-worktree in MAIN so that intermediate builds are not committed
  (16 MB each). At the very end: `git update-index --no-skip-worktree app/src/main/jniLibs/arm64-v8a/libslicy.so` and commit the final library.
- 23:27 first WIP commit 1fef190 pushed.
- 2026-12-16 01:20 ALL agents stopped by the usage limit of the first model (resets Dec 18 03:00 UTC). Container restarted ~07:36.
  State then: E1, O, N1 implemented (reports saved to brief/reports/<step>.json, status "not reviewed"); A1a and G1 implementation
  interrupted shortly before their reports (work is in the trees). Session continues on another model; commit trailer in
  checkpoint.sh changed to "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>".
- 07:45 WIP commit 2872666 pushed (E1 sources + O files). engine-resources.zip(.version) now also skip-worktree in MAIN (un-skip at the end).
- LAN stand-ins: 3 instances now (restart all with tools/lan-up.sh after a container restart):
  .work/lan (192.168.77.1) printerlink/NET; .work/lan2 (192.168.77.2) APP tree tests; .work/lan3 (192.168.77.3) GL tree tests.
- slicy-step.js now reports reviewsMissing and returns an error if both reviewers return nothing.
  slicy-step-resume.js = same but implement prompt without base (to reuse cached implementations of the first launches).
- 07:47 relaunched: E1 review (wii40g4xa / wf_f325dec4-541, resume), O review (ww3reum93 / wf_06ce7239-33b, resume),
  N1 review (wmctbh23m / wf_d996ed4f-934, resume), A1a continuation (w3in0kdoo / wf_2ddd642c-cf3),
  G1 continuation (wd2ctqcfp / wf_bc6113f3-ec4).
- 07:55 PLAN v2 (two app tracks to shorten the critical path):
  APP  (work/app):  A1a -> A1b history+snapshots (+ guard test for info boxes) -> A2 dashboard live (3D hero + camera + full screen; needs G1, N2, A1b) -> A7 foreign-job 3D (needs E4 part 2)
  APP2 (work/app2, create from work/app after A1a is committed; merge main(E1) + work/net(N1)): A3 models UI -> A4 plates UI (E2) -> A5 paint UI (E3, G1) -> A6 STEP import (E4)
  Engine MAIN: E1 -> E2 -> E3 -> E4 (E4 also needs O). NET: N1 -> N2. GL: G1 (then merge work/gl into APP and APP2).
  Final: merge all into main, final multi-lens review, info-box audit over all screens, README/notices, 2.0.0, signed APK.
  New specs: steps/A2-dashboard-live.md, A3-models.md, A4-plates.md, A5-paint.md, A6-step-import.md, A7-foreign-jobs.md.
  Host libs per tree: .work/hostlib/<step> via tools/hostlib-snapshot.sh <name> (current -> v1 stays for GL/A1a until merged).
  When E1 is committed: un-skip engine-resources.zip(.version) and commit the 16-model bundle (needed by app trees).
  Stand-ins: lan (NET .1), lan2 (APP .2), lan3 (GL .3), lan4 (APP2 .4); tools/lan-up.sh restarts all.
- 07:57 spec critique workflow (w3wqtxee6 / wf_595ba4ea-544): coverage + feasibility critics over the queued specs.
- 08:55 N1 DONE (2 reviews, 1 fix round, verified; leftovers V1-1 camera address creds, V1-2 isDualNozzle vs caps -> fixed first in N3).
  My check: :printerlink:test 219 tests, 0 fail, 0 skip. Committed work/net f64c3a7 (not pushed, local branch).
  Result saved: brief/reports/N1.json. NOTE for F: A1a bundled Montserrat (OFL) -> THIRD_PARTY_NOTICES + licence screen need the OFL text.
- 08:57 launched N3 (wsycnq4xa / wf_e366536a-4d1), base f64c3a7, script slicy-step.js. Launch args in brief/launch/N3.json.
- 09:25 E1 DONE (2 reviews, 1 fix round, verified; leftovers R5 layer ranges, V1-1 bbox vs outline exclude area, V1-2 X2D 'auxiliary' -> fixed first in E2a).
  My check: :engine:test 43 tests, 0 fail, 0 skip. Commits on main: 0e422a7 (E1 incl. bundle 9d7d8169d3693ebe, un-skipped zip),
  9516bb9 (build scripts: SLICY_BUILD_DIR + -DSLICY_BBS_DIR; MAIN build unchanged, same sha). Pushed.
  hostlib e1 = b955c4c6... (/home/user/Slicy/.work/hostlib/e1). arm64 .so (a6459c60...) stays skip-worktree in MAIN until the end.
  BRIEF 6.4: decision "catalog printers = presets of selected model" recorded.
  Known pre-existing (v1 too): with enable_wrapping_detection (clumping detection) from a project, H2D/H2D Pro/H2S/H2C/P2S slices are
  refused 'Prime Tower is too close to clumping detection area' -> mention to E2b (prime tower per plate) or list in README Grenzen.
  F/README: THIRD_PARTY_NOTICES must cover all models' profiles, printer_ids.json, test resource auto_pa_line_dual.3mf (AGPL);
  phone start time/memory of the 16-model bundle unverified (PC: 0.4 s / 121 MB).
- 09:30 PAINT tree created: /home/user/Slicy/.work/painttree (work/paint) from 9516bb9; its .so skip-worktree.
  Launched E2a (wubt0y3wc / wf_d27fb648-11c, MAIN) and E3a (wjky2j6i1 / wf_a1d3e100-09f, PAINT); bases 9516bb9.
- 09:50 O DONE (2 reviews, 1 fix round, verified; leftovers V1-1 allow-list skips mangled C++ names, V1-2 README temp.step wording
  -> both added to E4 spec item 4). O's final files are already in HEAD via WIP commits (bccd6b7; tree clean), no separate commit.
  My check: build-occt.sh host short-circuits OK, 26 libs. KEY FINDING: damaged STEP files crash OCCT (SIGSEGV/stack overflow), not
  catchable in-process -> E4 spec now requires a project-less conversion entry point (JNI static + slicy_cli step-convert) writing an
  intermediate file + import of that result; child-process tests over bad/. A6 spec now requires an isolated service process
  (android:process=":step", isolatedProcess) for the conversion. Non-ASCII STEP names fix -> E4 (patch).
  F/README: OCCT notices (E4 writes them), +17.3 MB library.
- 10:55 status: A1a fix round 1 still running (final suite run; it chases a flaky "Can't create handler inside thread" in
  ShellJourneyTest), G1 in verify round 1, N3 in review, E2a + E3a implementing. WIP commit ef5add1 (E2a partial) pushed.
  CP-APP merge preview: main (E1) and net (N1) touch no app/ sources except assets; G1 touches app/build.gradle.kts +
  gradle/libs.versions.toml (LWJGL test deps), A1a does not -> merges should be clean (A1a may drop material-icons-core).
  OPTION to shorten the APP critical path after A1b: a third tree APP3 (.work/app3tree, work/app3, stand-in lan7 .7) for
  A5a -> A5b (needs E3b merged + G1), leaving APP with A3 -> A4 -> A6. Decide after A1b (watch memory: 5 workflows use ~5 GB).
- 11:15 G1 DONE (2 reviews, 18 findings, 1 fix round, verified; new minor leftovers V1-1 crash path in the OOM retry,
  V1-2 crease search quadratic in valence, V1-3 cap thinning / duplicate triangles). Result: brief/reports/G1.json.
  My check: gl suite with SLICY_GL_RIG=required -> 127 tests, 0 fail, 0 skip; all 41 pictures pixel-identical to the verifier's.
  Committed work/gl 748a46e (local). Pictures look right (hero close to the reference; plate neon look).
  NOTE for F: run gl tests with SLICY_GL_RIG=required (env var). The test JVM may take 3 GB (forkEvery 1); OOM killer once hit.
- 11:18 launched G1b (w3khxh1dz / wf_6873278e-662) in GL, base 748a46e, spec steps/G1b-gl-fixes.md (V1-1..V1-3 + PlateView
  detach cancel). CP-APP can merge work/gl at 748a46e already; merge G1b later (A1b does not touch gl/).
- 11:45 N3 DONE (2 reviews, 8 findings, 1 fix round, verified; leftovers V1-1 stale NoTable at the deadline, V1-2 KDoc wording
  -> first items of N2). My check: :printerlink:test 262 tests, 0 fail, 0 skip. Committed work/net da388a2 (local).
  Key facts: only rack printers (bit 60 of "fun") are asked; H2D start command byte-identical; app flow in N3.json notes_for_next
  (Mapped / NotNeeded / NoTable (start without mapping, as Studio) / Failed, NotSent, NoAnswer, Disconnected (block) / Cancelled);
  requestNozzleMapping blocks up to 60 s (call off the main thread). E2b spec updated with N3's NozzleSliceContext fields.
  Changed expectations (for F's behaviour-change list): withoutCredentials stricter; isDualNozzle/traysForNozzle follow capabilities.
- 11:47 launched N2 (whb2bjram / wf_2dd7c93f-e1d) in NET, base da388a2. Args in brief/launch/N2.json.
- 12:30 A1a DONE (2 reviews, 13 findings, 2 fix rounds; R3 rejected (consequence sentences stay), R4 Montserrat OFL -> F, R5 icons
  removed at CP-APP; final verify leftovers N1 BusyDialog/Looper flake (major, test-only race: StateFlow write on the engine thread
  resumes the collector inline under the Compose test interceptors), N2 font 2.0 landscape / split screen cut rows -> first items of A1b).
  Committed work/app f41e341. Report brief/reports/A1a.json. F spec got a list "Open items collected from the step reports".
- 12:45 CP-APP: merged into work/app main 9516bb9 (26e142d), net da388a2 (c8a38fc), gl 748a46e (fa9ad0e) - all clean; bbb8175 drops
  material-icons-core. My run: SLICY_GL_RIG=required :app:testDebugUnitTest hostlib e1 lan2 -> 208 tests, 1 failed (the known flake,
  SplitScreenShellJourneyTest), 0 skipped; rerun of Shell + SplitScreen journeys 2/2 green. Screens look right (send, printer form).
- 12:58 launched A1b (w5m26h5qt / wf_7138db84-803) in APP, base bbb8175. Args in brief/launch/A1b.json.
  NEXT after A1b: create APP2 (.work/app2tree, work/app2, lan4) from work/app -> A2a; APP continues with A3. Merge G1b into both
  when it is done (A1b/A3 must not touch gl/; A2a owns gl/Job*).
- 13:00 E2a DONE (2 reviews, 14 findings, 1 fix round, verified 64/64; leftover V1-1 object 'size' from copy 0 on another plate
  -> E2b item 1). E2a's files are in MAIN HEAD e4130ce via WIP commits (tree clean; no separate commit). My check: :engine:test
  64 tests (PrinterModels 38, Plates 13, Engine 13), 0 fail, 0 skip. hostlib snapshot .work/hostlib/e2a = 396f289f... Report reports/E2a.json.
- 13:02 launched E2b (w5zsi664q / wf_72da4cc5-0d0) in MAIN, base e4130ce (items first: V1-1, clumping detection prime tower fix).
- 13:05 E3a DONE (2 reviews, 13 findings, 1 fix round, verified 72/72; leftover V1-1 -PslicyCli not a file input). INCIDENT: PaintTest
  @AfterClass deleteRecursively followed the link cli-data/system and deleted all 2862 files of native/.work/resources/profiles
  (11:13-11:24 UTC); the agent restored them from the zip. I verified: 2874 files, checksum 9d7d8169d3693ebe = .version, all zip
  entries byte-identical, no extras; rechecked after my PAINT run. Rule added to BRIEF.md ("Deleting files") + SAFETY RULE in launches.
  My check (PAINT): :engine:test --rerun 72 tests (PrinterModels 30, Engine 13, Paint 29), 0 fail, 0 skip. Committed work/paint c4c6707.
  host-paint lib df718adf..., jniLibs c347945a... (skip-worktree). MERGE NOTE: after merging work/paint into MAIN add
  p->refuse_while_painting() to E2a's plate calls that delete or move objects; JNI blocks of E2 and E3 both appended.
- 13:12 launched E3b (wshp77xm1 / wf_2ea0149a-564) in PAINT, base c4c6707. Args in brief/launch/E3b.json (V1-1 + safe temp cleanup first).
  Running now: G1b (fix r1), N2, A1b, E2b, E3b. Load ~3.6/4, 10 GB free.
- 13:25 merge preview work/paint (c4c6707) x MAIN (e4130ce): 5 conflicting files (Models.kt, NativeEngine.kt, engine_scene.cpp,
  slicy_core.hpp, slicy_jni.cpp), all appended blocks. Copies are plate-local (instance_plates map, no world offsets) -> paint rays
  work per copy. New spec steps/M1-merge-paint.md: I do the TEXTUAL merge myself in MAIN (keep both blocks; JNI table plates
  then paint), build host lib, commit "Merge work/paint ..." with trailers, write bases/M1; then launch M1 (semantic integration:
  guards for plate calls, painting on any plate, plate filaments incl. painted ones (prime tower!), remap across plates, slice/export
  with paint, thumbnails, additive proof vs both parents, memory).
  MAIN ORDER RULE: when E2b is done -> if E3b is done: merge + M1, then E4; else E4 first, then merge + M1 (A5a needs M1, A6 needs E4).
  NEVER cd into a worktree in a foreground command (happened again at 13:24 with painttree; restored at once).
- 14:45 G1b DONE (2 reviews, 7 findings, 1 fix round, verified: gl 142 / app 173, 0 fail, 0 skip). Leftovers V1-1 (report claim on
  edgeSpacing wrong for the perforated plate: strength 0.74 vs 1.00 before R2; decide dimming intent) and V1-2 (snapshotRenderer
  `|| unmade` branch untested) -> first items of A2a (APP2 owns gl/Job*). Open issues: hole rims dotted at the line cap; twin check
  +13..23% time on 1.3M mesh. Report brief/reports/G1b.json.
  My check: SLICY_GL_RIG=required :app:testDebugUnitTest --rerun lan3 hostlib current -> 173 tests, 0 fail, 1 skip (ProjectJourneyTest,
  needs -PslicySampleProject; rerun with it 1/1 green); all 74 pictures md5-identical to the verifier's. Pictures look right.
  Committed work/gl (see bases/G1b-done). NEXT: merge work/gl into work/app after A1b (A1b does not touch gl/), and into APP2.
- 14:55 PLAN at A1b's end (APP): (1) my suite run on A1b's tree; commit A1b; (2) merge work/gl 7c1f4fd into work/app (-m with
  trailers); (3) add -PslicySamples to app/build.gradle.kts test block (systemProperty slicy.samples + inputs.dir) so A2a and A3
  both have it (commit "Pass the recorded printer status samples to the app tests"); (4) git worktree add .work/app2tree -b
  work/app2 work/app; lan4 up; (5) launch A2a (APP2; first G1b V1-1/V1-2 + A1b leftovers touching the dashboard) and A3 (APP).
  Host lib for both: .work/hostlib/e1 (work/app has E1's Kotlin engine API). A4 later needs main@E2b merged + hostlib e2b.
- 16:20 N2 DONE (2 reviews, 14 findings incl. 4 major, 1 fix round, verified 426). R1 departure CONFIRMED by me: RTSPS plans never
  fall back to port 6000 (file tunnel on H2/P2S/X2D); unknown models start on 6000 with one RTSPS fallback per plan.
  My check: :printerlink:test --rerun IT+samples -> 426 tests / 25 classes, 0 fail, 0 skip. Camera code imports JDK + own module only.
  Committed work/net 9dd2e88. Report reports/N2.json. App notes (A2b): one CameraStream per printer shared by hero + full screen;
  close() off main thread (<= 2 s); CameraState.Unreachable(cause enum)/Unsupported(cause enum) -> app maps to DE/EN; render on
  arrival; keep last picture during short interruptions (X1C drops about once a minute); CertificateProblem -> cameraPinnedCertificate.
- 16:22 launched N2b (w1ls9w3mo / wf_d2be8919-37d) in NET, base 9dd2e88: V1-1 back-off cap after sessions with pictures, V1-2 late key
  frame with in-band parameter sets, V1-3 H.265 CRA->BLA, access-unit boundaries without marker bits, TLS renegotiation.
  Merge work/net into APP2 before A2b (after N2b), and into work/app before A4 if A4 needs anything new from net (N3 already there).
- 17:05 E3b DONE (2 reviews, 8 findings incl. 3 major (perf on 1.3M mesh, height range O(n) per call, seam 'random' rule), 1 fix
  round, verified 106/106). Leftover V1-1 merge note: TestFiles cleanup into MAIN's test classes -> M1 item 9 (with E3b's other merge
  notes: print sequences / per-plate maps renumbering, custom gcodes per plate, support_enforcers_json signature, linesWith).
  My check (PAINT): :engine:test --rerun -> 106 tests (PrinterModels 30, PaintTools 31, TestFiles 3, Engine 13, Paint 29), 0 fail,
  0 skip; profiles 2874 files, 9d7d8169d3693ebe, 0 links. host-paint lib 83b4ffe8..., cli 7d9655f1..., jniLibs c3623420... (skip-wt).
  Committed work/paint 13b9c18 (bases/E3b-done). Report reports/E3b.json.
  NEXT (MAIN ORDER RULE): E3b is done -> when E2b finishes: commit E2b, hostlib snapshot e2b, textual merge of work/paint 13b9c18
  into MAIN (keep both blocks), build host lib, commit merge, bases/M1, launch M1; E4 after M1.
- 17:40 E2b DONE (2 reviews, 17 findings incl. 2 major, 1 fix round, verified 99). Leftover V1-1 loadGcode memory estimate x2.8 with
  arcs -> first item of M1. Final E2b state = MAIN 068ba0f (WIP commits; tree clean). My check: :engine:test --rerun 99 tests
  (PrinterModels 38, CopiesAndPrimeTower 5, GcodeLoading 9, Plates 13, NozzleGrouping 6, PlateSlicing 15, Engine 13), 0 fail, 0 skip;
  profiles intact. hostlib snapshot .work/hostlib/e2b = 3024bb3c... Android lib bfce7394... Report reports/E2b.json.
- 18:05 MERGE work/paint 13b9c18 into MAIN = 0b1b85e (pushed): 8 conflicting files resolved by me (both blocks, plates first; dropped
  Impl::build_toolpaths/export_3mf decls removed by E2b; refuse_while_painting in remove_object + slice). Host build exit 0, no
  warnings, lib 487f9b9b...; :engine:test --rerun 162 tests, 0 fail, 0 skip; profiles intact. Android lib NOT rebuilt (M1 does it).
- 18:08 launched M1 (w47crdoqm / wf_7a8dcdaa-879) in MAIN, base 0b1b85e. Args brief/launch/M1.json. After M1: hostlib snapshot e3,
  then E4 (STEP) in MAIN. App trees get MAIN for A4 (plates UI; hostlib e2b or e3) and A5a (paint UI; needs e3).
