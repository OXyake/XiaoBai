# READY no-wake feeding investigation (host only)

No device commands were executed. No reproducible Java feeding defect was found. The reported target run (reads=332, bytes=16318464, wakes=0, audio_callbacks=0, status=0) cannot establish actual CAE write count because its counters precede the readiness gate. No ASR is present in this probe.

## Verified behavior

`tests/feed_loop_verify.py` extracts and compiles the actual current while loop, substituting only clock calls, synthetic ALSA reads and a CAE double. It uses the real ReadyGate. At 64ms synthetic read intervals, completion at 64ms yields cooldown drain at 1088ms, first write at 1344ms, deadline at 19344ms and last write at 19328ms. Result: 304 reads (including the separately represented cue-request read), 282 consecutive writes, 22 discarded reads, no early zeroing or stale bytes. A final read crossing the deadline is discarded. Deliberately inserting a wipe before write or stale synthetic read contents fails with `zeroed or stale before write`. This proves Java loop behavior under the synthetic schedule, not actual target/native scheduling or wake accuracy.

The speech deadline begins on first admitted read, giving the complete 18-second admission interval. Every complete read during it goes to CAE unless a checked error/deadline aborts. The first cue-request read, cue preparation/playback, 1000ms after completion, four subsequent complete reads, and any read finishing after the speech deadline do not feed CAE. Therefore one second after audible completion is not guaranteed readiness; the extra four-read drain can drop speech onset. No captured evidence pins the user's utterance to those discarded reads, so this is not an established root cause.

The original minimal probe also reuses one array and wipes it after synchronous CAEAudioWrite. Factory AlsaRecorder instead allocates a fresh array each read and calls the listener synchronously; CAEEngine.writeAudio calls JNI synchronously. Existing disassembly shows JNI GetByteArrayElements -> native CAEAudioWrite -> ReleaseByteArrayElements before returning. There is no newly introduced before-write wipe. These observations do not establish whether opaque native internals retain invalid pointers; host tests cannot validate native lifetime or native queue freshness.

The parent directory is not a Git repository. Before/after comparison used current source, the retained original minimal probe, factory Java sources and existing native disassembly; no Git history is claimed. The initial git diff command fell back to directory comparison and its apparent deletions were not actual edits.

## Added diagnostic, no feeding policy change

`WakeMinimal.java` now emits count-only diagnostics after cleanup:

- `feed`: attempts (immediately before JNI), successes/failures after return, successful bytes, discarded reads/bytes, first/last write monotonic milliseconds and maximum inter-write gap. An exception during JNI leaves attempts greater than successes+failures. Hard halt may omit reports.
- `raw_activity phase=discarded|cae_input`: scanned block/byte count, nonzero byte count and sum of unsigned-byte squares, measured before wiping or native writing. It retains no sample arrays or PCM, adds no files/network, and does not interpret raw array slots as PCM16/24 or claim speech energy. These are byte activity measurements; nonzero data does not prove speech or freshness. The fixed counters use long arithmetic, with a bounded per-read scan and no loop logging. Target overhead is unmeasured.

No shared gate, JNI declarations, model/lib hashes, resource locator, card/rate/block/queue, callbacks, head control or production files changed. Diagnostic counters have an independently calculated synthetic fixture check.

## Build

Run `python3 /root/work/xiaobai-ai/spikes/cae-format-probe/build_verify.py`.

PASS: inherited 85 ABI/argument assertions; callback-format fixtures/windows/caps/concurrency; exact-loop feeding/counters and mutation tests; shared gate/playback tests; byte-identical JNI declarations against successful integration; forbidden-interface audit; API19 compilation and DEX035.

Artifact: `/root/work/xiaobai-ai/spikes/cae-format-probe/cae-format-probe.jar`

SHA-256: `ef88ad164b76cfd28c9a9423d03433b26a7b42849056117dab2a72e6cdf8d543`

Size: 21880 bytes. Full build evidence: `build/host-verification.log`, `build/summary.json`. Not deployed or device-tested. The README's previous artifact hash describes the pre-diagnostic build; this report and build/summary.json identify the current artifact.
