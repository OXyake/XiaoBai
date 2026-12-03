# Host-only comparison: format versus ASR probe

No device commands, production changes, audio saves, or new acoustic trials were performed. The directory is not a Git checkout; comparison used actual recursive source diff. Trial counts (ASR reads279/300, no_wake, audio_callbacks0; format wakes1/callbacks966; integration wakes2/audible2) are supplied context, not independently recovered logs.

## Findings grounded in source

* CAEJni.java and AlsaJni.java are byte-identical across the two trees (no diff). Static volatile int caeHandle/pcmHandle and callbacks (IIFII)V, ([BIII)V remain unchanged. CAENew resource locator, hash constants, native absolute paths, card3/rate96000, block=size/2, queue=block*4, raw feed and same-thread teardown are unchanged.
* ASR WakeMinimal.java:145 constructs NativeAsr before run():155 loads CAE. NativeAsr loads xiaobai_asr by library search path; vendor libraries still use absolute paths. Preserve /vendor/lib:/system/lib:/data/app-lib/com.xiaobai.core-2 for the currently verified installation; this historical suffix is not universally portable.
* The capture deadline is constructed AFTER NativeAsr returns (:155). Reported init1144ms delays wall-clock readiness but does not consume args.seconds. Hashing and CAE/ALSA initialization DO consume that budget. capture_started=1 (:112) follows successful pcm_start_record, before the first read/write. decoder_ready is not capture readiness. External process and chat-delivery clocks are separate.
* ASR audioCb increments audioCallbacks unconditionally BEFORE MemoryWindow.audio (:32–34). Thus prewake rejection, exact512 gate, candidate PCM interpretation and decoder accuracy cannot explain zero audio callbacks. Decoder.decode runs only after accepted wake/window and native capture cleanup (:157–161); no_wake means recognition was never exercised.
* Wake count semantics changed: format counts every final Java wake; ASR counts only captureActive && window.wake accepted (:29), at most one. These counters are not directly equivalent. Before first wake, timer tick does not lock; window.audio returns without locking. There is no apparent ordinary prewake lock contention path to discard the first wake. A wake outside captureActive could be hidden; raw wake count instrumentation would falsify this.
* ASR replaces synchronized sample scans with a 96KB RAM buffer/tryLock copy; no audio scan/decode occurs prewake. Adds a daemon sleeping5ms and polling volatile state, plus main-loop done/tick checks. These add scheduling wakeups, not evidence of CPU saturation. Native create sets all model thread options to1 and disables Vulkan (native_asr.cc:49–52). Resident native threads/memory effects are unmeasured; configuration does not prove idle runtime behavior.
* MemoryWindow timeout cannot terminate no-wake capture: tick only ends when accepted=true. Read totals alone cannot establish elapsed duration or CPU starvation. A positive read means bytes returned, not that wake-bearing acoustic samples reached the engine.

## Native symbol evidence

Host ELF copies inspected with readelf --dyn-syms --wide and -d:

* libcae-baseline.so SHA256 c105d80c178ee4cc1e59219f36dd7d1d3b2f9b8a6ae8c9834a47e6311db51c1e (matches probe).
* libalsa-jni-baseline.so SHA256 5bc1cc207e9cd4d5efcce4ba42115fecd2aa71eb9fbbf37c70b9a7e076310bd8 (matches probe).
* releases/media-stop-20261113_204724/libxiaobai_asr.so SHA256 979d267dfa343eed83228fc8b45f6714cc2952333751485a719fc57c81b35dea. Installed ASR byte identity was NOT verified by this host-only investigation.

No common defined dynamic symbols between inspected ASR and CAE, or ASR and ALSA. Both vendor libraries have SYMBOLIC BIND_NOW. However ASR exports definitions satisfying CAE undefined _Znaj, _ZdaPv, _Znwj, _ZdlPv, __cxa_begin_cleanup, __cxa_call_unexpected; ALSA imports the subset _Znaj, _ZdlPv, __cxa_begin_cleanup, __cxa_call_unexpected. Vendor libraries depend on libstdc++.so; ASR has no DT_NEEDED libstdc++.so. This is a plausible runtime-resolution interaction, not observed interposition or incompatibility. SYMBOLIC protects own definitions, not these undefined imports. Actual Android linker scope/dependency binding remains unverified. No evidence supports a CAE JNI-name collision.

## Ranked falsifiable hypotheses

1. **Speech outside live feeding interval / readiness coordination failure.** Supported by failed ready notification in context, new initialization before capture, and short bounded interval. Prediction: a same-session, promptly delivered live-ready cue with confirmed in-window speech restores wake in the original format artifact and possibly ASR. If original format succeeds but ASR repeatedly fails under matched coordination, timing-only explanation weakens.
2. **Current capture/environment differs from earlier successful trials.** Reads alone cannot rule out input quality, ownership or hardware state. Prediction: the unchanged successful format artifact also fails under reliable readiness now. Stop there and investigate capture state; do not multiply ASR variants.
3. **Native ASR load/model residency changes CAE operation.** Changed load order is certain; runtime effects are not. Symbol imports above give a specific loader hypothesis; model memory/threads give a distinct resource hypothesis. Prediction: on a controlled format-code background, library-load-only causes failure if loading is sufficient; load-only succeeds but constructed resident model fails if initialization/residency is required. CPU/thread/RSS and read/write latency must support a resource attribution. Moving decode later alone is not a test: decode is already after cleanup.
4. **Java wake admission or added timer changes behavior.** Source exposes changed wake count semantics, but cannot hide audio callbacks. Prediction: raw wake callbacks >0 while accepted_wakes=0 implicates admission; removing only timer on matched code improves behavior if timer overhead is material. Need measured scheduling/read latency, not read totals.

ABI mismatch and callback PCM format are low-ranked for this symptom: declarations/handles/feed remain equal, and PCM conversion is downstream of absent callbacks. Host results do not prove ARM execution.

## Bounded parent-owned A/B protocol (not executed)

First pair only: A = unchanged successful format artifact; B = unchanged ASR artifact. Same current library search path, hashes, model, requested20-second budget, microphone exclusivity, user position/phrase and quiet output. Retain each artifact's sufficient independent hard timeout; verify process exit and restore listener/watchdog after each. Do not use integration playback acknowledgement as readiness: that occurs after a wake and changes output behavior.

Prearrange a reliable real-time visual ready indicator to the user, driven from the current live process's exact capture_started marker, with run identity and expiry. Parent must observe a still-running process, deliver the indicator immediately, and confirm the user saw it and spoke during the active interval. Do not launch from a chat countdown. If transport cannot deliver a live cue before expiry, mark trial INVALID_TIMING, restore, and stop; do not treat a later 'done' as evidence. Prefer a feeding-ready marker after the first successful CAE write and remaining-budget timestamp in a separately reviewed diagnostic variant; current marker alone proves recording started, not first successful feed. No cue audio or head action is required.

If A fails, stop the pair and diagnose current capture/timing. If A succeeds and B fails with valid timing, permit one A repeat to check temporal drift, then stop and inspect evidence. This first stage is at most three attended runs, not unlimited retries.

Only if A/B separation is real, prepare matched host-tested format variants that change one factor: (1) original plus library-load-only; (2) same plus NativeAsr constructor before CAE, held resident and closed after capture. No ASR RAM collection is needed for these wake/count controls. Compare load-only against no-load, then model-resident against load-only. Reordering imports is a later separate test, not combined with deferred initialization. Collect numeric raw/accepted wake counts, first/last successful write times, active duration, read/write max duration, thread CPU deltas/thread count and RSS; no audio persistence. Record actual library hashes/maps before claiming loader evidence. If no deterministic separation emerges, stop for diagnosis rather than more variants.

## Host verification / changes

Fresh API19 javac builds in scratch succeeded for both actual source trees. Format HostTest:85 assertions PASS; FormatTest numeric fixtures/windows/invalid lengths/caps/concurrency PASS. ASR MemoryTest queue/copy/erasure/contention/deadline/malformed/admission tests PASS. ARM JNI was not executed. Only this report was added to the project; source, existing JARs and build outputs were not changed. No deterministic defect explaining the observed failure was established, so no speculative fix was made.

Reproduction script: /root/.hermes/cache/scratch/cae_investigate.py. Latest compiled classes and symbol dumps: /root/.hermes/cache/scratch/cae-investigation-j24_4umy/. Initial script had a quoting syntax error, corrected before successful execution. Readelf parser also corrected to exclude table header from symbol intersections; reported zero common defined symbols is the corrected result.
