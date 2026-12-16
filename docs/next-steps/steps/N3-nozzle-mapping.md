# Step N3 — the nozzle mapping that printers with a nozzle rack need before a job starts

Tree: NET (`/home/user/Slicy/.work/nettree`, branch `work/net`). You may change only
`printerlink/`. Step N1 (all printer families) is committed in this tree — read its code and its
report `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/N1.json` first (where they differ,
the code is authoritative).

Commands (NET tree):
```
T=/home/user/Slicy/.work/nettree
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T N3-<name> :printerlink:test -PprinterlinkIt=/home/user/Slicy/.work/lan/it.properties -PprinterlinkSamples=/tmp/claude-0/s/909065034985/scratchpad/research/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data --console=plain
```

## Goal

N1 left out the nozzle mapping. Bambu Studio does not start a job on printers with a nozzle rack
(H2C, H3C, P3C — and possibly others under some conditions) until the printer has answered a
`get_auto_nozzle_mapping` request; then it puts `nozzle_mapping` into the print command:
- request: `DevNozzleMappingCtrl::CtrlGetAutoNozzleMappingV0/V1`
  (`/home/user/bambulab/bambustudio/src/slic3r/GUI/DeviceCore/DevMappingNozzle.cpp` ~84-290);
- answer: `ParseAutoNozzleMapping` (~296);
- gate: `SelectMachineDialog::CheckErrorSyncNozzleMappingResultV0/V1` (`src/slic3r/GUI/SelectMachine.cpp`
  ~7344-7475) — "The printer is calculating nozzle mapping";
- use in the print command: `SelectMachine.cpp` ~3795-3800.
Without it, "Unterstütze weitere Druckermodelle" is likely broken for these printers.

## Work

1. Read the upstream code above and everything it calls; write down (in your report, with file
   and line) exactly: for which printers/conditions Studio requests the mapping (rack printers;
   the H2D or other two-nozzle printers with a dynamic nozzle map?), which version (V0/V1) when,
   every field of the request and where its value comes from (per-plate slice data such as used
   logical nozzles with extruder/diameter/volume type, nozzles by filament, the filament change
   sequence, whether the plate supports a dynamic map, the AMS/spool mapping chosen by the user),
   the answer's fields and error codes, timeouts/retries, and how the result enters the print
   command.
2. Implement it in `:printerlink`: plain data classes for the inputs (the engine exposes the
   per-plate data in step E2b, which runs in parallel — name your fields after upstream's so that
   the app can map them; do not depend on `:engine`), `PrinterSession.requestNozzleMapping(…)`
   that sends the request with a new sequence id, matches the answer by `sequence_id`, parses
   result/errno/reason/mapping like `ParseAutoNozzleMapping`, with timeout and cancel; and the
   start command gains `nozzleMapping` exactly where upstream puts it — only for the printers and
   conditions where Studio sends it. The H2D start command stays byte for byte as it is unless
   upstream sends the mapping to the H2D too: then implement it for the H2D as upstream does and
   say so prominently in the report (it changes the command for the user's own printer).
   Capabilities: a flag telling the app that a printer needs the mapping before a start.
3. Additive only: existing APIs keep their signatures and behaviour; new parameters at the end
   with defaults.

## Tests

Unit tests for the request bytes (per version, per family, from constructed inputs that mirror
what upstream would compute for an H2C job with two filaments on the rack), the answer parser
(success, each error, unknown fields), the session round trip against the stand-in broker (a
fake printer in the test answers the request; no answer → timeout state; a stale answer with
another sequence id is ignored), and the start command with and without mapping (H2D unchanged,
byte for byte, against the existing golden test). All existing tests green.

## Done means

All `:printerlink` tests pass (counts; say which were skipped and why); the report contains the
upstream analysis of item 1 and the public API with one line each, and lists what only a real
rack printer can confirm.
