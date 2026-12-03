# Bounded CAE output format diagnostic

Current feeding investigation and count-only CAE-write/raw-byte diagnostics:
[`FEED-INVESTIGATION.md`](FEED-INVESTIGATION.md). Current artifact SHA-256 is
`ef88ad164b76cfd28c9a9423d03433b26a7b42849056117dab2a72e6cdf8d543`.

## Audible readiness (host verified, no device execution)

Shared sources: `../cae-ready-common/src/com/xiaobai/probe/{ReadyGate,ReadyPrompt}.java`.
Both builds run the shared ready/timer/playback tests with the integration's Android
host doubles. They verify successful-start plus actual-read gating, no feeding during
cue/cooldown/four discarded blocks, minimum 12-second window, completion timeout,
late completion rejection, prepare/error failure, owner-thread release and idempotent
cleanup. JNI declarations are checked byte-for-byte against the successful integration.

Listen for **在呢**, wait about one second after it finishes, then say the wake phrase
and command. Playback uses STREAM_MUSIC at the existing device volume. Do not speak
based on `capture_started=1`. The explicit `phase=speech_window_open monotonic_ms=...`
marker is emitted only when feeding can begin. Earlier markers identify PCM start,
first successful read/cue request, prepare, playback start, completion and cooldown/drain.
The first successful read is discarded; ALSA continues draining throughout async prepare,
playback and 1000ms cooldown, then four more complete reads are discarded. Completion
must arrive within 7000ms of request, or admission fails closed. Missing/hash-mismatched
cue, prepare errors and playback errors also abort. No retry, network or transcript file.
Normal cleanup releases MediaPlayer on its HandlerThread before native close/destroy;
native cleanup still runs if prompt cleanup throws. A blocked native read is bounded by
the process watchdog, which cannot promise Java cleanup after hard halt.

Existing cue source: `/root/work/xiaobai-ai/spikes/cae-wake-integration/zaine.mp3`.
Required target cue path (fixed, locally hash checked): `/data/local/tmp/cae-ready/zaine.mp3`.
Parent staging commands below are supplied only, **not executed**:

```sh
adb shell mkdir -p /data/local/tmp/cae-ready
adb push /root/work/xiaobai-ai/spikes/cae-wake-integration/zaine.mp3 /data/local/tmp/cae-ready/zaine.mp3
adb shell /system/bin/busybox sha256sum /data/local/tmp/cae-ready/zaine.mp3
adb push /root/work/xiaobai-ai/spikes/cae-format-probe/cae-format-probe.jar /data/local/tmp/cae-format-probe/cae-format-probe.jar
adb shell /system/bin/busybox sha256sum /data/local/tmp/cae-format-probe/cae-format-probe.jar
```

SHA-256:

* `zaine.mp3`: `9bd8a6b558a32d9f2f23483abc25b876e7d92cad8e2b64e2e90253f57cb82275`
* `cae-format-probe.jar`: `75ca9b08fff14e43197fdb0c8830ccc71cbe361b06a19ba0195bb4fa204636db`

API19 compile, DEX035 magic, existing host suites and shared ready tests all PASS.
The build uses `javac -parameters`, matching the ASR build, to avoid the installed D8
anonymous-class parameter metadata failure. Target audibility/timing remain untested.


Separate copy of `../cae-wake-minimal`; original spike and production unchanged. Entry class remains `com.xiaobai.probe.WakeMinimal` for a minimal lifecycle diff. Artifact: `cae-format-probe.jar`. No device commands were executed by this worker.

Build: `python3 /root/work/xiaobai-ai/spikes/cae-format-probe/build_verify.py`.
Actual API19 bootclasspath compile, D8 min-api19 / DEX035, inherited 85 argument/ABI assertions, numeric fixtures, window boundaries, malformed lengths, sample/histogram caps and concurrent callbacks pass. Build output and SHA-256 are in `build/summary.json` and `build/host-verification.log`. Tests use synthetic arrays, never recorded audio.

## Modes and parent command

Modes remain `validate|init|capture seconds[1..20] /absolute/gongzi.jet`. `capture` is now the format mode. Parent stages this JAR and the original hash-checked model in `/data/local/tmp/cae-format-probe`, verifies staged hashes, establishes exclusive microphone ownership, and uses the existing restoration procedure. See `BASELINE.md` for original native ABI, side effects, timeout and restoration requirements; its old artifact paths are historical, not this build's commands.

Run validation and init as separate invocations before capture by replacing only `capture` below with `validate`, then `init`. This exact device-shell command is supplied for parent execution only:

```sh
CLASSPATH=/data/local/tmp/cae-format-probe/cae-format-probe.jar /system/xbin/busybox timeout -s KILL 45 /system/bin/app_process /system/bin com.xiaobai.probe.WakeMinimal capture 18 /data/local/tmp/cae-format-probe/gongzi.jet
```

Parent should use an attended designated phrase such as “公子小哥，今天天气怎么样”, after hearing the local cue finish and waiting about one second. `capture_started=1` alone is not readiness. There is no transcript, ASR, cloud call or command execution. No NativeAsr path is included: that was optional and remains a later usability experiment. Numeric instrumentation sees all active callbacks; it does not assume callbacks before wake are absent. Final `wakes` is the actual Java wake callback count.

## Measurements and bounds

* `format` reports active callback calls, valid bytes, rejected lengths, outside-window callbacks, monotonic active duration and aggregate bytes/sec.
* Twenty fixed one-second arrival windows begin at `speech_window_open`, after cue/cooldown/four-block drain and end immediately before cleanup. Each row reports its actual duration, callback count, bytes and bytes/sec; the final partial window uses its partial denominator. Empty windows are included. Startup hashing/init and normal native cleanup are excluded. Callback arrival timing is not sample presentation timing; wake gating, buffering and scheduling can distort rate.
* Length histogram stores the first 32 distinct valid lengths exactly; further distinct lengths increment `histogram_overflow`. Counts for already stored lengths continue. Zero-length callbacks are valid. Null, negative, out-of-array or >1MiB lengths are rejected by the observer. Original null/length checks still abort the main capture loop. Observer's extra >1MiB rejection is reported without changing the inherited capture policy.
* `candidate=PCM16LE_unverified`: interpret each adjacent byte pair as signed little-endian 16-bit, independently in each callback. Report sample-weighted DC, raw RMS, DC-removed RMS, exact rail count (-32768/+32767), clipping fraction and odd trailing byte count. Ignore odd trailing bytes; never concatenate them across callbacks. Analyze at most 4,000,000 samples total, reporting `skipped_samples` beyond that cap. Counters use long arithmetic, with sum-of-squares safe under this bound.
* No raw callback bytes are copied, retained, printed, written, transmitted or modified. Arrays supplied by JNI remain borrowed. Existing ALSA input buffer is wiped after each write and on normal teardown. No sample buffer needs a new finish wipe. Aggregate counters survive solely for reporting.
* The observer uses a synchronized bounded scan (at most 524288 samples per valid callback), fixed arrays, and no per-callback formatting/I/O or decode. Concurrent callbacks serialize briefly; this is not lock-free and target overhead is unmeasured. Reports are formatted once outside normal feeding. No decoder can block a callback because none is included.

## Interpretation and limitations

A rate near 32000 bytes/sec is consistent with 16kHz mono PCM16 but does not establish that format: other packing/channel/rate combinations can yield the same throughput. Candidate amplitude/clipping values do not establish byte order, channel arrangement, actual acoustic clipping, AEC, valid speech, or downstream decoding. Factory 16000-Hz ASR configuration shows intended consumption, not independently verified callback format. Both callback integer parameters are ignored; param2 is a native pointer, never sample-rate metadata. No raw samples or transcripts are available for later analysis.

Native calls, card3/96000 input, buffer=size/2, queue=block*4, immutable hashes/resource locator, handle checks, same-thread close/destroy, native ABI remain inherited. The Java watchdog is now `max(12,seconds)+22` seconds; setup must finish within 20 seconds, leaving the entire speech window and 2 seconds for cleanup. External 45-second timeout covers the shown 18-second invocation including VM startup. Forced halt can skip cleanup/reporting/wipes and cannot guarantee termination during uninterruptible kernel sleep. Parent must verify OS-confirmed process exit and restore microphone/service state after every run. Native implementation side effects and callback lifetime bugs cannot be excluded by host tests or the DEX reference audit.

This artifact proves host build and diagnostic arithmetic only. Device format, timing overhead, wake behavior, acoustic command integrity and ASR usability remain unmeasured.
