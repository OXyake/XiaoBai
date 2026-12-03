# CAE → local ASR memory diagnostic (candidate)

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
adb push /root/work/xiaobai-ai/spikes/cae-asr-memory-probe/cae-asr-memory-probe.jar /data/local/tmp/cae-asr-memory-probe.jar
adb shell /system/bin/busybox sha256sum /data/local/tmp/cae-asr-memory-probe.jar
```

SHA-256:

* `zaine.mp3`: `9bd8a6b558a32d9f2f23483abc25b876e7d92cad8e2b64e2e90253f57cb82275`
* `cae-asr-memory-probe.jar`: `c156eaa234e3f3e4b9c117869121f4decce3ec734bf02d9dc49a8e2957190579`

API19 compile, DEX035 magic, existing host suites, lifecycle order tests and shared ready tests all PASS.
The build uses `javac -parameters`, matching the ASR build, to avoid the installed D8
anonymous-class parameter metadata failure. Target audibility/timing remain untested.


Build-only artifact. No device commands were executed. This copies the successful
cae-format-probe CAE/ALSA JNI declarations and capture recipe, then replaces numeric
format scanning with one bounded post-wake RAM window. Production files are untouched.

## Build and verify

```sh
python3 /root/work/xiaobai-ai/spikes/cae-asr-memory-probe/build_verify.py
```

Output: `cae-asr-memory-probe.jar`; compile uses Android API19 bootclasspath and D8
`--min-api 19`, with asserted DEX035 magic. `build/summary.json` contains its hash;
`build/host-verification.log` includes commands and javap descriptors. Host tests cover
pre-wake rejection, one-shot wake admission, borrowed-array copying, bounded capacity,
erasure, malformed callback rejection, unknown format rejection, deadline exclusion,
timeout without callbacks, and nonblocking callback lock contention. The latter holds
the consumer lock until after the callback must have returned; it is not a target
latency benchmark. No fake transcript is used and host tests do not invoke ARM JNI.

## Exact future invocation (not executed)

After separately authorizing capture, confirming exclusive microphone ownership,
verifying the installed native library/model locations, and staging this JAR, the
following are the device-local commands using the parent-verified core and model paths.
Run validation before any separately authorized capture:

```sh
CLASSPATH=/data/local/tmp/cae-asr-memory-probe.jar /system/bin/busybox timeout -s KILL 85 /system/bin/app_process -Djava.library.path=/vendor/lib:/system/lib:/data/app-lib/com.xiaobai.core-2 /system/bin com.xiaobai.probe.WakeMinimal validate 20 /data/local/tmp/cae-format-probe/gongzi.jet candidate-pcm16le-mono-16000 /data/data/com.xiaobai.core/files/content/models
```

For capture, use the identical command with `validate` replaced by `capture`.
Preserve `/vendor/lib:/system/lib` when adding the core library directory: replacing
`java.library.path` with only the core directory caused `NoSuchAlgorithmException`
during SHA-256 input verification, before probe native loading. The parent verified
that the same staged JAR succeeds with the corrected path (`inputs_verified=1`,
`status=0`). This is validation evidence only; no capture or ASR success is implied.
No Java source or binary change is needed for this startup correction.
Do not redirect stdout/stderr to files. `validate` verifies the original CAE/ALSA
libraries and gongzi.jet hashes without native loading. `init` preserves CAE-only
initialization. Both use the same five arguments. No installer or deployment script
is provided. An external runner must restore prior listener/watchdog state and verify
process exit before relinquishing capture ownership.

## Experimental lifecycle result

The parent-reported target failure has the sequence `ready_gate_closed`, `cue_released`,
`pcm_close=0`, `CAEDestroy=0`, then SIGSEGV in a CAE worker before transcript.
The CAE disassembly shows `IvwRunStep` at the reported worker path and
`CAETerm` joins two stored pthreads, but this does not prove that nested or
callback workers are all joined before the Java destroy call returns.

The capture variant therefore uses this bounded contract:

1. close Java callback admission (`captureActive=false`, then `window.close()`);
2. release the prompt on its owner HandlerThread;
3. close PCM on the capture owner thread;
4. keep the CAE handle/object alive while the local decoder consumes the RAM
   window; and
5. terminate the dedicated probe process with `Runtime.halt` after decode and
   Java buffer erasure. CAE native destroy is deliberately deferred to process
   teardown in capture mode.

`window.close()` rejects late callbacks and marks an incomplete window invalid;
it is a callback admission barrier, not a native worker join. This change is a
minimal crash-avoidance experiment. It cannot claim that CAEDestroy joins every
CAE worker, and it cannot prove the native root cause without a matched target
rerun. Init mode retains explicit CAEDestroy for its existing diagnostic.

## Format and capture contract

* Unknown/missing format fails before native loading. The exact explicit format token
  is a candidate override: signed PCM16 little endian, mono, 16000 samples/second.
  Observed 512-byte callbacks and approximately 32KB/s do NOT independently establish
  channel packing, endianness, sample rate or echo cancellation. The last callback
  integer is an opaque native pointer, never format metadata.
* The first final CAE wake callback after `speech_window_open` is accepted; later wakes cannot
  reset or extend the window. A local readiness cue precedes feeding; no controller routing occurs.
* Admission ends at the earlier of 3000 monotonic milliseconds or 96000 copied bytes
  (48000 candidate samples). The final 512-byte block is clipped to the even remaining
  capacity. Only post-wake callback bytes enter the queue; no pre-roll is retained.
* Callback arrays are borrowed, never retained or modified. The callback uses tryLock
  and at most one 512-byte arraycopy, without logging, JNI decode, sleep, allocation,
  or blocking lock acquisition. Contention/malformed blocks invalidate the utterance.
* A timer closes admission even when no further callbacks arrive. The capture-owner
  thread alone reads/closes ALSA; capture keeps CAE allocated until process exit. After PCM cleanup it converts
  the RAM queue to signed shorts, erases the queue, calls local decode, then wipes its
  short array in finally. Incomplete capture or contention is never decoded.
* `seconds` remains accepted in 1..20, but requests `max(12,seconds)` seconds of
  useful speech opportunity after readiness. ASR can finish earlier after its one accepted
  wake and three-second RAM window. Setup/cue/drain must finish within 20 seconds
  after decoder initialization (or earlier if the overall watchdog requires it), leaving the full requested window plus 2 seconds cleanup. Capture also reserves 15 seconds before the overall watchdog for decode/teardown; slow initialization aborts rather than shortening the speech window.
  The independent process watchdog is `max(12,seconds)+57` seconds from main entry, covering
  model initialization, capture, decode and cleanup. Decoder initialization still precedes CAE; startup order is unchanged. JNI read/close/decode cannot be
  cancelled safely; hard deadline terminates the process without concurrent native
  destruction. Such termination cannot promise execution of Java finally blocks.

## Exact existing decoder API

`src/com/xiaobai/core/NativeAsr.java` is byte-identical to the existing core source;
this equality is asserted on every build. It loads `libxiaobai_asr.so`, calls
`new NativeAsr(modelDirectory)`, `decode(short[] pcm, int count)`, and `close()`.
There is no service, Context, Binder, cloud client or reflection dependency.
The existing JNI exports are `Java_com_xiaobai_core_NativeAsr_create`,
`Java_com_xiaobai_core_NativeAsr_decodeNative`, and
`Java_com_xiaobai_core_NativeAsr_destroy`. The native source configures sherpa-ncnn
at 16000 Hz, greedy search, one thread; decode appends its existing 4800-sample silent
tail and returns actual recognizer text. Seven existing local model files are required.
Native library/model reads are required; **no captured audio file is read or written**.

Output consists of statuses/counters, format candidate label, initialization/decode
milliseconds, and returned text with line breaks flattened. No callback bytes or
exception details are printed. Existing proprietary native libraries can emit their
own diagnostics; the DEX audit does not certify opaque native internals.

## Privacy boundary and remaining blocker

All probe-owned PCM byte/short buffers are explicitly zeroed on normal/error Java
paths. The existing native decoder creates raw-short/float vectors and internal
feature/stream storage without secure erasure (`offline-core/native/native_asr.cc`).
Unmodified JNI cannot guarantee wiping those native copies; normal process exit
releases its address space but is not secure physical-memory erasure. Hard termination
also skips explicit wiping. If “erase buffers” requires verified erasure of **every
native/JVM copy**, this exact-decoder diagnostic is blocked on an audited native
secure-erasure implementation (including sherpa-ncnn internals). Do not claim that
stronger guarantee from this artifact.

## What this can establish

Build and host tests establish API19/DEX035 packaging and Java admission/queue safety,
not command recognition. A separately authorized attended target run can return real
local-decoder text from CAE callback audio and determine whether a spoken command
survives this candidate interpretation. It cannot establish production command routing,
AEC, reliable wake-plus-command onset retention, or recognition accuracy from one run.
The parent has verified device `validate` startup with the corrected library path
above. No capture run or recognized command is claimed here.
