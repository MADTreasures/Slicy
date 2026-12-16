# Step N2b — the camera stream on real-world firmware: reconnects, late key frames, H.265 resumes, picture boundaries, renegotiation

Tree: NET (`/home/user/Slicy/.work/nettree`, branch `work/net`). You may change `printerlink/**`
only. Step N2 (the live camera, package `io.github.madtreasures.slicy.printerlink.camera`) is
committed in this tree. Read its report
(`/tmp/claude-0/s/909065034985/scratchpad/brief/reports/N2.json`: `impl.summary`,
`impl.notes_for_next`, `rounds[0].fix.open_issues`, `rounds[0].leftover`) and its code first.
Where a report and the code differ, the code is authoritative. Same commands and stand-ins as N2
(Gradle log names start with `N2b-`).

The orchestrator confirms N2's deliberate departure R1: RTSPS plans never fall back to port 6000,
which is the file tunnel on H2, P2S and X2D. Models that cannot be resolved start on port 6000
with one RTSPS fallback per plan. Keep this.

## Work

1. **Reconnect after short sessions** (N2's leftover V1-1). After a session that showed pictures,
   the wait before the next connection is capped at a few seconds: 1, 2, 4, then at most 5 s, as
   bambuddy does (`camera_profiles.py:52-68`). The growth to 30 s stays for attempts that showed
   no picture at all. Two viewers that take the camera from each other then reconnect every few
   seconds, not every second, so N2's R2 stays answered. Write an integration test in which the
   stand-in ends every session after a few seconds of packets; it bounds the wait between
   sessions and the share of time with pictures. Adjust the R2 tests to the new rule and state
   the numbers.
2. **Late first key frame with parameter sets only in the stream** (N2's leftover V1-2). The
   key-frame allowance (`keyFrameMs`) applies while complete access units arrive and no key frame
   has been seen yet, whether the parameter sets are known or not. Report `NO_PARAMETER_SETS`
   only when a key frame came without them, or at `keyFrameMs`. Test: `H264_IN_BAND` with
   `stripParameterSets` and the first IDR after `pictureMs` must reach Streaming. Add the same
   case for H.265.
3. **H.265 resume at a CRA** (N2's leftover V1-3). Where decoding resumes at a CRA in the middle
   of a connection (after a loss, a discontinuity, or the delivery's drop for a slow listener),
   rewrite that CRA's `nal_unit_type` to `BLA_N_LP` (18). Its leading pictures are dropped
   anyway, so the decoder starts a new coded video sequence and the POCs do not collide. Write
   ffmpeg decoding tests, as N2's existing ones, for a loss and for an overflow that span an IDR:
   no decoder errors, and the frame count is as expected.
4. **Picture boundaries without marker bits** (from N2's open issues). The research reports a
   P2S firmware that stamps every frame with the same RTP timestamp (`camera_profiles.py:95-99`).
   An access unit then ends only at a marker bit; without one it never ends. Also end an access
   unit where the next picture starts:
   - an access unit delimiter;
   - a parameter set or SEI after a VCL NAL unit;
   - H.264: a slice with `first_mb_in_slice == 0` after a VCL NAL unit;
   - H.265: a slice segment with `first_slice_segment_in_pic_flag == 1` after a VCL NAL unit.

   These are the boundary rules of the standards. Write tests with streams that have identical
   timestamps, with and without marker bits, for H.264 and H.265; ffprobe must decode the written
   access units with the right frame count. For such a stream `presentationTimeUs` stays 0.
   Document that the app must render on arrival.
5. **TLS renegotiation** (from N2's open issues). bambuddy traced few-second drops on the P2S to
   TLS renegotiation (`CHANGELOG.md:2894`). Make the RTSP stand-in able to start a TLS 1.2
   renegotiation in the middle of a stream (server side, e.g. `SSLSocket.startHandshake()` again
   with TLS 1.2 only). Check that `TlsEngineSocket` handles it with the JDK and the Conscrypt
   provider and that the stream goes on. If a provider refuses it, say exactly how, and make the
   stream reconnect at once, as an ordinary short session, not as a refusal. Also check MQTT and
   FTPS, which use the same socket, with one renegotiation each.

## Tests and checks

The complete `:printerlink:test` passes with `-PprinterlinkIt` and `-PprinterlinkSamples` (counts
per class, 0 skipped). Every new test must fail on the base `9dd2e88` or its mutant; show it with
a scratch copy, as N2 did. The privacy test (only the configured IP is contacted) stays green.

## Done means

The report gives the new timing rules with numbers, the boundary rules and how they were tested,
the renegotiation result per provider, the test counts, and every changed KDoc. It also gives the
notes for the app step A2b, which builds the camera view on this package: the states, the
render-on-arrival rule, and how to keep the last picture during short interruptions.
