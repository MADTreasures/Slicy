# Step A2b — the printer's camera live in the dashboard

Tree: APP2 (`/home/user/Slicy/.work/app2tree`, branch `work/app2`). Same ownership rules,
commands and settings as step A2a (read its spec: `/tmp/claude-0/s/909065034985/scratchpad/brief/steps/A2a-dashboard-3d.md`,
sections "Ownership" and the commands; Gradle log names start with `A2b-`, screenshots into
`/tmp/claude-0/s/909065034985/scratchpad/agents/A2b/shots`, new strings into
`strings_a2b.xml` in `values/` and `values-de/`). Step A2a is committed in this tree; `:printerlink`
now contains the camera clients of step N2.

Read first: `reports/A2a.json` (the dashboard, the full-screen container), `reports/N2.json` (the
camera API: `CameraStream`, its states, frames as JPEG or as H.264/H.265 access units in Annex-B
form with parameter sets, the stand-in camera servers in `:printerlink`'s test fixtures, the
certificate handling and the second pinned fingerprint), `reports/A1b.json` (info-box tests) —
all in `/tmp/claude-0/s/909065034985/scratchpad/brief/reports/`. Where a report and the code
differ, the code is authoritative.

## Goal

"Integriere die Druckerkamera mit Live-Übertragung": the reference image's "Live" mode shows the
printer's camera picture live, in the hero and in full screen.

## Work

1. **Hero "Live"** through N2's `CameraStream`:
   - JPEG printers (P1, A1 families): decode off the main thread (`BitmapFactory`, reuse
     bitmaps), show the newest frame; video printers (X1, H2, P2S and newer — including the user's
     H2D): a `MediaCodec` decoder for H.264/H.265 (choose it through `MediaCodecList`; configure
     from the parameter sets — `csd-0/1/2` —, feed access units with their flags and timestamps,
     render to the `Surface` of a `TextureView`/`SurfaceView`; handle size changes, decoder errors
     and restarts; an unsupported codec is a state, not a crash);
   - aspect ratio kept (letterbox), a small live indicator; the states as one short line each
     with ⓘ: connecting, printer has no camera, LAN live view switched off on the printer (say
     where to switch it on, behind ⓘ), wrong access code, certificate differs (offer the same
     accept dialog as for the printer connection with the camera's certificate details, and store
     the second fingerprint as N2 defines — in a small store of this tree keyed by the printer's
     serial, removed together with the printer through a one-line hook), unreachable, stopped;
   - lifecycle: the stream runs only while the Live hero (or its full screen) is visible and the
     app is in the foreground; leaving the tab, switching to "3D", screen off or app in background
     closes it promptly (socket released); coming back reconnects; never in the background
     service;
   - privacy: frames are never written to storage; nothing but the printer is contacted (N2).
2. **Full screen** for "Live" in A2a's container: landscape when the phone is turned, immersive,
   the status overlay, close and back.
3. **Strings** German and English complete; explanations behind ⓘ.

## Tests

- Unit tests: camera state → UI state mapping; the stream lifecycle controller (opened only when
  visible and in the foreground; closed on every exit path); the video path as far as it can be
  separated from `MediaCodec`: from N2's ffmpeg H.264 and H.265 clips record the `MediaFormat`
  (csd buffers, size) and the exact input buffers with flags and timestamps that the app would
  queue, write them as Annex-B and decode that with ffmpeg — frame count and size must equal the
  clip; repeat with a dropped key frame and with a size change in mid-stream (the decoder set-up
  must restart). Robolectric cannot decode with `MediaCodec`: say clearly in the report that real
  decoding on a phone is unverified.
- Journey tests with the stand-in printer and N2's stand-in camera servers (test fixtures): a
  JPEG camera — let the fake printer report an identity whose camera kind is the port-6000 JPEG
  stream (e.g. a P1S; adapt the fake printer additively) → the picture appears in the screenshot;
  camera off ("disable") → the state line; wrong access code; certificate differs → the dialog;
  full screen open/close; leaving the tab closes the socket (assert on the test server); after a
  Live session there is no new file in the app's files or cache directories.
- Extend A1b's info-box tests with your screens/states.
- Whole app suite, lint, API check.

## Done means

All app tests pass (counts), lint and API check clean; the report describes the camera lifecycle,
the decoder set-up, the states, the certificate handling, every file changed outside the files
this tree owns (with a one-line reason), the strings added, the screenshots' paths, and what only a
real phone and printer can confirm (video decoding, latency, the real camera certificates).
