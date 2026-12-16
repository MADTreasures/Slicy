# Step A5b — paint mode: fill tools, consequences of each kind, speed

Tree: APP (`/home/user/Slicy/.work/apptree`, branch `work/app`). Same rules, commands and settings
as step A5a (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/A5a-paint-mode.md`;
Gradle log names start with `A5b-`, screenshots into
`/tmp/claude-0/s/909065034985/scratchpad/agents/A5b/shots`, new strings into `strings_a5b.xml`).
Step A5a is committed in this tree — read its code and report
(`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/A5a.json`), and E3b's report for the fill
tools and rules (`reports/E3b.json`).

## Work

1. **Further tools per kind** — what E3b provides, in A5a's overflow sheet, presented simply: smart
   fill (with angle), bucket fill (colour), height range and gap fill where the kind has them; for
   supports "nur Überhänge" with an angle. Each with undo/redo as one step and a short explanation
   behind ⓘ. Leave a tool out only for a hard reason and name it.
2. **Consequences**, as one short line each with ⓘ: support enforcers while supports are off → the
   action "Stützen einschalten" (E3b's one-call fix); seam painting and the seam setting (what E3b
   says about their interaction). Slicing uses the paint; the app only shows the invalidated
   result as for any other change.
3. **Speed**: measure on the PC with the GL rig and a ~1M-triangle mesh: the round trip per stroke
   sample (engine + upload + frame) and the frame time; report the numbers and the expected factor
   on a phone; make the uploads incremental or coalesce more if the simple way is too slow.
4. **Strings** German and English complete; classify your strings and extend A1b's info-box test
   lists.

## Tests

- One journey step per tool offered per kind, asserting the triangles the engine reports as
  changed (smart fill of one cube face stops at the edges; bucket fill; height range; gap fill;
  overhang-only); support enforcer under one arm of `tshape.stl` → "Stützen einschalten" → slice →
  support appears under that arm; seam enforcer and blocker change the seam (compare with the engine
  facts E3b names).
- The timing test with the dense mesh (report numbers; do not make the suite flaky — no hard
  thresholds that a loaded machine misses).
- The rig-based tests ran (0 skipped). Whole app suite, lint, API check.

## Done means

All app tests pass (counts; 0 skipped in the rig tests), lint and API check clean; the report lists
the tools per kind (and any left out with the reason), the timings, the strings added, every file
changed that this tree does not own (with a reason).
