# Next steps (developer notes)

> **Status: historical.** These notes describe the state of version 2.0.0. Every step listed
> here was finished in version 2.1.0, and its report is in `reports/`. Nothing in this folder
> is open work. The patches in `partial/` are superseded by the finished steps and must not
> be applied. For the current state of the app read the `README.md` at the top of the
> repository.

Working notes from the 2.0.0 session, kept as a record of how the work was split. Not part
of the app. `PROMPT.md` was the task for the agent that continued after 2.0.0.

Paths in these files that start with `/tmp/claude-0/s/909065034985/scratchpad/brief/` mean this
folder; `.../scratchpad/tools/` means `tools/` here.

- `STATE.md`: log of what was done and checked.
- `BRIEF.md`: the shared rules for every work step.
- `steps/`: one work order per step.
  - Done in 2.0.0: E1, E2a, E2b, E3a, E3b, O, N1, N2, N3, G1, G1b, A1a, A1b.
  - Done in 2.1.0: M1 (plates and painting together), N2b (camera fixes), E4 and A6 (STEP),
    A2a (3D live view in the dashboard), A2b (camera view), A3 (printer models in the app),
    A4 (plates in the app), A5a and A5b (painting in the app), A7 (foreign jobs),
    F (final check and release).
  - Open: none.
- `reports/`: the reports of the finished steps (API notes, open issues).
- `partial/`: the unfinished changes of M1 and N2b as they stood when the 2.0.0 session
  stopped. Both steps were finished later, so these patches are kept only as a record and
  no longer apply to the code.
- `tools/`: helper scripts for builds, tests, the LAN test printer and the APK check.
  Their paths refer to the old container.
- `slicy-step.js`: the workflow script that ran each step.
