# Capture lifecycle experiment — host verification only

Parent-supplied observation: PID23473/TID23727 crashed SIGSEGV139 after selected wake, audible ready prompt, three-second RAM window, ready_gate_closed, cue_released, pcm_close0 and CAEDestroy0. Stack: libcae.so 350ac,23cb8,2ba14,2ba6c,2c058,24bc8,37838 then pthread; unmapped fault68cf162e. No new device commands were run for this change.

Confidence: strong evidence the faulting thread is executing CAE worker code after reported destroy return; moderate confidence destruction invalidated worker state; unproven exact freed object, ownership, or missing join. Host objdump maps 37838 to a call to IvwRunStep. Existing evidence/CAETerm.txt under releases/cae-standalone-init-probe shows queue breaks, pthread_join for handles at offsets108c/1090, queue teardown, and CAEDel. Two visible joins do not prove all nested workers terminate. Other plausible causes remain earlier heap corruption or native runtime interaction (see INVESTIGATION.md). No evidence establishes a decoder-native crash. The old Java source enters decode only after run()'s destroy finally, so scheduling alone cannot determine whether decode had begun by the fault.

## Implemented contract

Capture mode never calls CAEDestroy, including error/no-wake paths after successful initialization. Init mode preserves the old destroy diagnostic. No CAE free is attempted on failed initialization. The dedicated process retains CAE handle and callback receiver through decode; it must never be reused as a long-lived service.

After the capture loop returns/throws: set captureActive=false; close MemoryWindow under its owner lock; wipe input array; close readiness/prompt; close PCM on the same owner thread. The owner lock serializes with any in-progress bounded copy; callbacks retain tryLock and never wait. Premature owner closure invalidates accepted partial audio. Delayed audio/wake callbacks cannot refill or reopen the window. Prompt release waits up to1000ms, then thread join up to300ms; PCM close still executes if prompt close throws. Prompt/PCM error skips decode and reaches outer buffer wiping/decoder close and final halt. There is no competing cleanup thread.

On normal completion, convert/copy valid completed RAM window, wipe byte queue, decode while CAE remains allocated, emit result, wipe shorts/queue, close decoder, emit summary, Runtime.halt(status). The marker cae_cleanup=deferred_to_process_exit reports retention, not worker termination or hardware release.

The overall watchdog remains max(12,seconds)+57 seconds from main entry (69..77s), polls at most100ms, and invokes halt124. Capture deadline is min(overall-15s, after-decoder-init + max(12,seconds)+22s); existing readiness reservation and capture checks are unchanged. These are wall-clock targets subject to scheduling, not guarantees that native close/decode returns. The independent external85s KILL deadline remains required. A blocked JVM/native/kernel path can defeat in-process timing; uninterruptible kernel sleep can defeat even KILL. Hard exit skips finally and explicit memory erasure. Only confirmed OS process exit permits restoring another capture owner. Native address-space reclamation is not secure erasure, native deinitialization, or verified hardware reset.

## Tests/build

Observed RED: actual-source lifecycle order guard failed because capture unconditionally destroyed CAE. Java closed-window test failed with missing close method. GREEN: build_verify.py passes structural order guard, real MemoryWindow behavioral tests (partial closure, complete closure, no-wake closure, delayed audio/wake/after-erase rejection), existing capacity/copy/deadline/contention tests, shared ReadyGate and ReadyPrompt doubles. Structural order assertions do not execute JNI or prove runtime ordering inside the vendor library.

Actual javac -parameters -source8 -target8 with API19 android.jar bootclasspath and D8 --min-api19 completed; DEX035 and forbidden-interface audit passed. NativeAsr and JNI declarations remain byte-identical to existing reference sources. Artifact: cae-asr-memory-probe.jar,22660bytes,SHA256 c156eaa234e3f3e4b9c117869121f4decce3ec734bf02d9dc49a8e2957190579. Logs/receipt: build/host-verification.log and build/summary.json. No raw-audio file, network, head-motion interface, production code, or device changes.

## Remaining acceptance blockers

This is a host-built crash-avoidance experiment, not a demonstrated target fix or transcript. Retained CAE workers can still execute queued work during decode; co-resident decoder/native state remains a risk. Candidate PCM16LE mono16000 format remains unverified. A matched target trial must establish transcript or decode status and OS-confirmed exit before listener restoration.

Separate parent observation: core PID23728 restarted during probe native init despite PAUSE, before the crash. This capture-owner exclusivity failure remains unresolved and must be investigated independently; the lifecycle patch neither fixes nor explains it. Do not perform another attended trial until the parent establishes exclusive capture ownership and reliable restoration.
