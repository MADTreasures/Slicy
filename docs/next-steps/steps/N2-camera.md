# Step N2 — the printer's camera as a live stream, in the local network only

Tree: NET (`/home/user/Slicy/.work/nettree`, branch `work/net`). You may change only
`printerlink/`. The previous steps (N1: all printer families, status, start command, FTPS
download; N3: nozzle mapping for rack printers) are committed in this tree — read its code first, especially the model/capability
table and what the status says about the camera, and its report
`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/N1.json` (`notes_for_next`: `CameraInfo`
with `streamPath`, `PrinterCapabilities.camera`, `PrinterEndpoint.model`, the order of trust for
the model).

Commands (NET tree):
```
T=/home/user/Slicy/.work/nettree
bash /tmp/claude-0/s/909065034985/scratchpad/tools/gw2.sh $T N2-<name> :printerlink:test -PprinterlinkIt=/home/user/Slicy/.work/lan/it.properties -PprinterlinkSamples=/tmp/claude-0/s/909065034985/scratchpad/research/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data --console=plain
```

## Goal

The app shall show the live picture of the printer's camera ("Integriere die Druckerkamera mit
Live-Übertragung"). `:printerlink` gets the network side of it: plain Kotlin/JVM, our own
protocol code, no third-party library, nothing but the printer in the local network. Decoding
and display happen in the app later (Android `MediaCodec` for H.264/H.265, `BitmapFactory` for
JPEG) — this module delivers frames.

Bambu Lab printers have two kinds of camera interface (sources:
`/tmp/claude-0/s/909065034985/scratchpad/research/OpenBambuAPI/video.md`,
`ha-bambulab/custom_components/bambu_lab/pybambu/bambu_client.py` (ChamberImageThread) and
`const.py`, `bambuddy/`, upstream `/home/user/bambulab/bambustudio/resources/printers/*.json`
(`"liveview"` capability blocks), `src/slic3r/GUI/MediaPlayCtrl.cpp` / `DeviceCore`):

1. **JPEG stream over TLS, TCP port 6000** (P1 and A1 families): after the TLS handshake the
   client sends an 80-byte authentication packet (user `bblp`, access code); the printer then
   sends frames, each a 16-byte header with the payload length followed by one JPEG image.
2. **RTSP over TLS, port 322** (X1 family, H2 family, P2S and newer):
   `rtsps://bblp:<access code>@<ip>:322/streaming/live/1`, video H.264 (be ready for H.265).
   The status reports `ipcam.rtsp_url` ("disable" when LAN live view is switched off on the
   printer). Upstream also knows plain `rtsp://` without TLS (`DeviceManager.cpp` ~3708,
   `MediaPlayCtrl.cpp` ~597): this module never connects without TLS — a reported plain
   `rtsp://` URL is the state "unsupported".

Unverifiable here: there is no printer. Build exactly to the documented wire formats, verify
against independent implementations where possible (ffmpeg), and list what only hardware can
confirm.

## Work

1. `camera/ChamberImageClient` — the port-6000 protocol: build the auth packet, read frames
   robustly (length sanity limits, JPEG start/end markers, resynchronise or fail cleanly on
   garbage), deliver complete JPEGs.
2. `camera/RtspClient` — RTSP 1.0 over TLS: OPTIONS, DESCRIBE (SDP), SETUP with
   `RTP/AVP/TCP;unicast;interleaved=0-1`, PLAY, keep-alive (per session timeout),
   TEARDOWN; authentication Basic and Digest (MD5, `qop=auth` and without qop), CSeq handling,
   `Content-Base`/control URL resolution, interleaved `$` framing mixed with RTSP responses.
   SDP: video track, payload type, codec, `sprop-parameter-sets` (H.264) / `sprop-vps/sps/pps`
   (H.265). RTP: sequence numbers and loss handling (drop the damaged access unit, wait for the
   next key frame), timestamps, marker bit. Depacketizers: H.264 (single NAL, STAP-A, FU-A) and
   H.265 (single, AP, FU). Output: access units in Annex-B format with key-frame flag and
   presentation time, plus the parameter sets (also when they only arrive in-band), and the
   picture size parsed from the SPS if that is cheap and reliable (otherwise leave it to the
   decoder).
3. `camera/CameraStream` — one façade for the app: chooses the kind from the live status and
   the capability table (RTSP when the printer reports an RTSP URL or belongs to such a
   family; port 6000 otherwise; if the first kind is refused at connection level, try the
   other once), runs a reader thread, reports states — connecting, streaming (with the kind,
   codec, size), disabled on the printer, wrong access code, certificate problem (with the
   certificate details), unreachable, unsupported codec, closed — and delivers frames through
   a listener. Reconnects with back-off while it is open; `close()` stops everything promptly
   and releases the socket. No frame queue that can grow without bound: if the consumer is
   slow, drop (JPEG: keep the newest; video: drop until the next key frame).
4. **Safety.** The only host ever contacted is the configured printer IP after `LanGuard`; a
   URL from the status is used only for its path, never for its host (ignore it entirely if it
   names another host). TLS exactly like MQTT/FTPS (`TlsEngineSocket`, `PrinterTrustManager`:
   Bambu CA with the serial number as common name, or the certificate the user accepted). The
   camera service might present a different certificate than MQTT: then report the certificate
   problem state with the details so that the app can let the user accept it — the endpoint
   gets an optional second pinned fingerprint for the camera; never fall back to unchecked TLS.
   The access code never appears in logs, exception messages or `toString()`.
   Ports: 6000 and 322 are the printers' ports; add test-only port overrides to the endpoint as
   new parameters at the end with defaults (never insert parameters), so that tests can use
   unprivileged ports.
5. **Tests.**
   - Unit: auth packet bytes (compare with the documented layout), frame parser with split
     and merged TCP segments and garbage, SDP parsing (real-world samples from the research
     material if any), Digest authentication (RFC 2617 test vectors), RTP parsing,
     depacketizers with hand-built packets including loss and reordering.
   - Against an independent implementation (ffmpeg cannot act as an RTSP server that answers
     DESCRIBE/PLAY — `-rtsp_flags listen` is for receiving published streams — and no RTSP
     server is installed): encode a short test clip with ffmpeg (`testsrc`, H.264 and H.265)
     and let ffmpeg's RTP muxer packetize it independently of our code
     (`ffmpeg -re -i clip.mp4 -c copy -f rtp -sdp_file <dir>/clip.sdp rtp://127.0.0.1:<udp port>`,
     once per codec — this produces FU-A/STAP-A for H.264 and FU/AP for H.265). A scripted RTSP
     responder in test code answers DESCRIBE with that SDP (control URLs rewritten), SETUP with
     `RTP/AVP/TCP;interleaved=0-1`, and on PLAY forwards every received UDP datagram as
     `$`,0,length,payload — behind a small TLS-terminating proxy in the test (JSSE server socket
     with the stand-in certificates of `/home/user/Slicy/.work/lan/certs`, see how
     `LanIntegrationTest` trusts them). `RtspClient` receives it; write the access units to a
     file and have ffprobe/ffmpeg decode that file: the number of decoded frames and the picture
     size must match the clip. Skip with `Assume` when ffmpeg is missing. Authentication and
     error paths (401 → retry with credentials, wrong code, `rtsp_url` "disable", server closes)
     against the same scripted responder.
   - Port 6000: a stand-in server in test code that speaks the documented protocol (TLS, checks
     the auth packet byte for byte, sends JPEGs made with ffmpeg or `javax.imageio`), including
     wrong code and connection loss; decoded pictures must equal the sent ones.
   - `CameraStream`: kind selection, fallback, reconnect, close during every state, slow
     consumer.
   - Privacy and trust, proven by tests: an `rtsp_url` naming another host (also a public one)
     makes the client connect only to the configured IP (assert on the test servers); a
     configured public IP is refused before any socket opens; a certificate mismatch gives the
     certificate-problem state, no frames and no unchecked retry; the access code is absent from
     all exception messages, `toString()` output and captured log output.
   - Put the stand-in camera servers (the port-6000 server and the RTSP responder with its TLS
     proxy and clip) into a `testFixtures` source set of `:printerlink` (Gradle's
     `java-test-fixtures` plugin), so that the app's tests can use them later with
     `testImplementation(testFixtures(project(":printerlink")))`; document how.
6. Existing tests stay green; additions to existing classes only where needed (additive).

## Done means

All `:printerlink` tests pass (counts; say which were skipped and why); the report lists the
public API of the camera package with one line each (the app agent builds on it), per protocol
what is source-backed and what is assumption, and what only a real printer can confirm.
