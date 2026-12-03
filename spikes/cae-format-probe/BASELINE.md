# Minimal factory ALSA → CAE wake probe

Host-built artifact: `cae-wake-minimal.jar`. No device command was executed for this delivery. Production files were not changed. This is a standalone `app_process` Java executable calling the original JNI libraries; no newly compiled native shim or factory APK class loader is needed.

## Behavior

Arguments: `validate|init|capture seconds /absolute/path/gongzi.jet`, exactly three arguments, seconds 1–20 inclusive. Each invocation is a fresh process.

* `validate`: SHA-256/readability checks of the two fixed installed libraries and original model; **does not load native code**.
* `init`: validates, loads CAE, disables its debug toggle, calls CAENew, verifies status=0 and nonzero handle, then destroys and checks its return.
* `capture`: additionally opens card 3 at 96000 Hz, checks return and handle, derives block=pcm_buffer_size/2 and queue=block*4, checks start status, requires each read to return exactly block bytes, feeds unchanged bytes to CAEAudioWrite, checks status, and zeroes the Java capture buffer. No conversion, resampling, synthetic audio, or mono AudioRecord substitution.

Callbacks only count wake events and audio callbacks (plus invalid callback lengths); they discard all payloads/angles/scores and perform no action. Native status, buffer size, byte/read counts, and final counts are printed. No audio file is opened for output. No factory app, head broadcast, beam control, cloud SDK, credentials/cache copying, metadata edits, or authorization bypass is included. All CAE nonzero returns abort without retry, including authorization errors. Handle values are not printed. A nonzero pointer after failed CAENew is not trusted or destroyed: native writes its output even on failure.

The seconds argument is a **total Java execution budget**, including input hashing/init/capture/cleanup, not a guaranteed capture duration. Capture reserves 500 ms for cleanup. A daemon watchdog calls Runtime.halt(124) at the deadline, including while the main thread is blocked in native code. Normal completion halts after cleanup to end native workers. No shutdown hooks race native teardown. Startup before main is outside that clock; an independent device timeout is required below. Neither Java nor userspace timeout gives a hard realtime guarantee under kernel uninterruptible sleep or scheduling starvation. Timeout can skip native cleanup and leave hardware state needing parent restoration.

## Build and host verification

```sh
python3 /root/work/xiaobai-ai/spikes/cae-wake-minimal/build_verify.py
```

Requires javac/java/javap and `/opt/android-sdk/{platforms/android-19/android.jar,build-tools/34.0.0/d8}`. Actual build: Java source/target8 with API19 bootclasspath, D8 --min-api19, DEX035. `build/host-verification.log` records commands and actual output; `build/summary.json` records artifact hash. Tests cover valid 1–20 budgets in all modes, rejected argument boundaries, field/callback descriptors, and forbidden references in final DEX. They do not load ARM libraries on the host. The forbidden-interface audit applies to the new DEX, not opaque vendor library internals.

## ABI evidence and native limitations

Original sources inspected under `/root/work/decompiled_voice/app/src/main/java/`:

* `com/iflytek/cae/jni/CAEJni.java`: exact native class and method descriptors.
* `com/iflytek/cae/CAEEngine.java`: CAENew(resource,"ivwCb","audioCb",null,target); static int caeHandle; callbacks `(IIFII)V`, `([BIII)V`.
* `com/iflytek/alsa/jni/AlsaJni.java` and `com/iflytek/alsa/AlsaRecorder.java`: native declarations, static int pcmHandle, buffer and queue recipe.
* `com/gowild/speechclient/processor/SpeechHandler.java:212`: G02 selects card3/96000; its PCM listener forwards bytes unchanged to CAE.

Fresh objdump outputs are in `evidence/`. CAENew at 0xa05cc uses JNI GetStaticFieldID (0x240) and at 0xa05e4 SetStaticIntField (0x27c), on GetObjectClass(target), so callback class need not be CAEEngine. ALSA setPcmHandle at 0x1bbc uses the same static-field ABI. These are pointer bit patterns in signed Java int; only zero is invalid, not negative.

ALSA pcm_open configures 2 channels, format enum3 (S24_LE, 32-bit containers), period1536/count8, supplied rate, device0, PCM_IN flag0x10000000. It publishes a handle **before** readiness checking and returns -22 on open/readiness failure; the probe requires both success status and handle. Failed-open resources are reclaimed by process exit (not unsafe reuse). pcm_buffer_size returns bytes. pcm_start_record returns pthread_create status. JNI pcm_read returns queue_read's exact byte count; queue_read waits on a condition until the requested amount exists. The native recording thread may exit on hardware read error without waking that queue, hence timeout is essential. pcm_close uses a mutex shared with native reads; it too may block, and the original code does not join its worker. Native cleanup races/bugs are inherited and not proven safe by host tests.

CAE init itself starts hardware-active work: CAEInit calls open_i2c_device and chip_loadinfo, which calls write_i2c_device/read_i2c_device. These original authorization/hardware operations remain intact and are now in the explicitly authorized scope. No claim is made that init is hardware-read-only. DebugLog(false)/showJniLog(false) suppress the exposed toggles but cannot guarantee silence of all vendor internals; native diagnostic/auth errors may still appear. The probe adds no raw audio logging/files; absence of every vendor-internal side effect has not been dynamically established. `libalsa-jni.so` also contains an unused pcm_is_opened helper with execl/popen; it is neither declared nor invoked here.

`libalsa-jni.so` depends on the device's original libtinyalsa.so plus platform libraries. Libraries remain at `/data/app-lib/com.gowild.voiceserver.man-1/`. Hash mismatches abort. Model original bytes encode 公子小哥; a callback does not return recognized text. No licensing portability, capture packing success, wake accuracy, false-accept rate, latency, or custom-APK compatibility is established until measured on the device. No production integration is justified by this host build alone.

## Parent-only review/staging/run/cleanup

These are commands for the parent to review and execute, **not commands already run**. Parent must first ensure exclusive microphone ownership, preserve current mixer/service state, and arrange restoration using its existing verified procedure. Do not initialize/re-enable the factory package. Do not guess a force-stop or service restart: production ownership belongs to the parent.

Use an already selected `ADB_SERIAL`. Fixed stage directory must not already contain another experiment. Stage only the DEX JAR and byte-identical model (not libraries, credentials, app data, or licensing caches):

```sh
adb -s "$ADB_SERIAL" shell 'test ! -e /data/local/tmp/cae-wake-minimal && mkdir /data/local/tmp/cae-wake-minimal && chmod 700 /data/local/tmp/cae-wake-minimal'
adb -s "$ADB_SERIAL" push /root/work/xiaobai-ai/spikes/cae-wake-minimal/cae-wake-minimal.jar /data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar
adb -s "$ADB_SERIAL" push /root/work/decompiled_voice/app/src/main/assets/gongzi.jet /data/local/tmp/cae-wake-minimal/gongzi.jet
adb -s "$ADB_SERIAL" shell 'chmod 600 /data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar /data/local/tmp/cae-wake-minimal/gongzi.jet'
adb -s "$ADB_SERIAL" shell '/system/xbin/busybox sha256sum /data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar /data/local/tmp/cae-wake-minimal/gongzi.jet'
adb -s "$ADB_SERIAL" shell '/system/xbin/busybox timeout --help'
```

Read back and compare hashes to build/summary.json and evidence/input-hashes.json. These templates assume the parent's existing root ADB shell and `/system/xbin/busybox` implements `timeout -s KILL SECONDS COMMAND`; verify help before using. Do not silently run without an independent timeout if that syntax/path is absent. An outer 20-second timeout includes VM startup and sends SIGKILL directly at deadline (no extra grace). The Java budget below is 18 seconds, leaving headroom inside that ceiling. Do not wrap only the host adb client in timeout; that can leave device work running.

Run separately, inspect each result before advancing:

```sh
adb -s "$ADB_SERIAL" shell 'cd /data/local/tmp/cae-wake-minimal && CLASSPATH=/data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar /system/xbin/busybox timeout -s KILL 20 /system/bin/app_process /system/bin com.xiaobai.probe.WakeMinimal validate 18 /data/local/tmp/cae-wake-minimal/gongzi.jet; rc=$?; echo PROBE_EXIT=$rc'
adb -s "$ADB_SERIAL" shell 'cd /data/local/tmp/cae-wake-minimal && CLASSPATH=/data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar /system/xbin/busybox timeout -s KILL 20 /system/bin/app_process /system/bin com.xiaobai.probe.WakeMinimal init 18 /data/local/tmp/cae-wake-minimal/gongzi.jet; rc=$?; echo PROBE_EXIT=$rc'
adb -s "$ADB_SERIAL" shell 'cd /data/local/tmp/cae-wake-minimal && CLASSPATH=/data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar /system/xbin/busybox timeout -s KILL 20 /system/bin/app_process /system/bin com.xiaobai.probe.WakeMinimal capture 18 /data/local/tmp/cae-wake-minimal/gongzi.jet; rc=$?; echo PROBE_EXIT=$rc'
```

Stop after any error, native authorization diagnostic, timeout, nonzero return, zero handle, or missing summary. Exit0 means only completed mode, not a wake acceptance. `capture_started=1`, positive read/byte counts and zero CAE write errors establish transport progress; `wakes>0` during an attended 公子小哥 trial establishes a callback, not selectivity. Init success alone is insufficient. No acoustic playback/test speech is generated by the program.

After every run parent must verify process absence and capture ownership and restore the previously saved hardware/service state, including after timeout. Use full process/cmdline inspection; do not kill unrelated app_process instances. Confirm no lingering probe before removing only these staged files:

```sh
adb -s "$ADB_SERIAL" shell 'rm /data/local/tmp/cae-wake-minimal/cae-wake-minimal.jar /data/local/tmp/cae-wake-minimal/gongzi.jet && rmdir /data/local/tmp/cae-wake-minimal'
```

If native code created unexpected files, rmdir deliberately fails rather than deleting unknown data. Inspect with the parent before further cleanup. Production restoration must be verified independently; this experiment has no production control or restore implementation.
