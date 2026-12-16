# Next steps (developer notes)

Working notes from the 2.0.0 session, kept so that the remaining work can continue in a new
session. Not part of the app. `PROMPT.md` is the task for the agent that continues.

Paths in these files that start with `/tmp/claude-0/s/909065034985/scratchpad/brief/` mean this
folder; `.../scratchpad/tools/` means `tools/` here.

- `STATE.md`: log of what was done and checked.
- `BRIEF.md`: the shared rules for every work step.
- `steps/`: one work order per step.
  - Done: E1, E2a, E2b, E3a, E3b, O, N1, N2, N3, G1, G1b, A1a, A1b.
  - Open: M1 (plates and painting together), N2b (camera fixes), E4 and A6 (STEP),
    A2a (3D live view in the dashboard), A2b (camera view), A3 (printer models in the app),
    A4 (plates in the app), A5a and A5b (painting in the app), A7 (foreign jobs),
    F (final check and release).
- `reports/`: the reports of the finished steps (API notes, open issues).
- `partial/`: the unfinished changes of M1 and N2b, stopped when usage ran out
  (`git apply`; `N2b-untracked.txt` lists its new files).
- `tools/`: helper scripts for builds, tests, the LAN test printer and the APK check.
  Their paths refer to the old container.
- `slicy-step.js`: the workflow script that ran each step.
