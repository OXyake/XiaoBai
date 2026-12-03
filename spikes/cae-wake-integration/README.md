# CAE wake → local Zaine prompt integration probe

This is an isolated `app_process` artifact. It reuses the verified JNI class names, callback descriptors, model locator, CAE authorization calls, and card 3 / 96000 ALSA recipe from `../cae-wake-minimal`. It does not modify production sources or start factory services, head control, network clients, or cloud SDKs.

`capture` preloads a local `zaine.mp3` with API19 `MediaPlayer` on a dedicated `HandlerThread` Looper. An accepted CAE wake callback dispatches that player. `WakeGate` admits one callback, suppresses callbacks while the prompt is playing, holds a 700 ms post-completion cooldown, and drains four capture blocks before reopening CAE writes. Repeated callback decisions and monotonic callback→dispatch/start/completion timings are printed. The callback and PCM payloads are not persisted. The prompt is read from a local path only.

The Java budget is 23 seconds; the parent must wrap each device run in an independent 25-second device-side timeout. A timeout can skip native cleanup, so the parent must verify and restore capture ownership after every attempt. No overall wake or speaker latency claim is made until the target run.

## Host build and tests

```sh
python3 /root/work/xiaobai-ai/spikes/cae-wake-integration/build_verify.py
```

The verified run produced API19 / DEX035 output, 105 gate/ABI/argument checks, MediaPlayer Looper-double teardown checks, and artifact SHA-256 `93e201b22955de3025977ecaa67c7a659603e0778492ca409678bfd8c9fd45b1`. The staged prompt SHA-256 is `9bd8a6b558a32d9f2f23483abc25b876e7d92cad8e2b64e2e90253f57cb82275`. Host tests cannot prove ARM native execution, CAE recognition selectivity, audibility, or physical latency.

## Parent-only staging and run

The parent owns all device commands and must first record the current capture owner, watchdog/listener state, mixer state, and restoration procedure. Stop if another recorder owns the microphone. Do not initialize or re-enable the factory package, copy private caches, change authorization metadata, or spoof hardware responses. Use an empty staging directory and a single device owner for the entire sequence:

```sh
ADB_SERIAL='selected-device'
HOST=/root/work/xiaobai-ai/spikes/cae-wake-integration
MODEL=/root/work/decompiled_voice/app/src/main/assets/gongzi.jet
adb -s "$ADB_SERIAL" shell 'test ! -e /data/local/tmp/cae-wake-integration && mkdir /data/local/tmp/cae-wake-integration && chmod 700 /data/local/tmp/cae-wake-integration'
adb -s "$ADB_SERIAL" push "$HOST/cae-wake-integration.jar" /data/local/tmp/cae-wake-integration/cae-wake-integration.jar
adb -s "$ADB_SERIAL" push "$HOST/zaine.mp3" /data/local/tmp/cae-wake-integration/zaine.mp3
adb -s "$ADB_SERIAL" push "$MODEL" /data/local/tmp/cae-wake-integration/gongzi.jet
adb -s "$ADB_SERIAL" shell 'chmod 600 /data/local/tmp/cae-wake-integration/*'
adb -s "$ADB_SERIAL" shell '/system/xbin/busybox sha256sum /data/local/tmp/cae-wake-integration/cae-wake-integration.jar /data/local/tmp/cae-wake-integration/zaine.mp3 /data/local/tmp/cae-wake-integration/gongzi.jet'
adb -s "$ADB_SERIAL" shell '/system/xbin/busybox timeout --help'
```

Compare device hashes with `build/summary.json`, the prompt hash above, and `../cae-wake-minimal/evidence/input-hashes.json` before native loading. Confirm the timeout supports `timeout -s KILL SECONDS COMMAND`; otherwise stop and use the parent’s reviewed equivalent. Run each mode separately and read back its complete output before advancing:

```sh
adb -s "$ADB_SERIAL" shell 'cd /data/local/tmp/cae-wake-integration && CLASSPATH=/data/local/tmp/cae-wake-integration/cae-wake-integration.jar /system/xbin/busybox timeout -s KILL 25 /system/bin/app_process /system/bin com.xiaobai.probe.WakeIntegration validate 23 /data/local/tmp/cae-wake-integration/gongzi.jet /data/local/tmp/cae-wake-integration/zaine.mp3; rc=$?; echo PROBE_EXIT=$rc'
adb -s "$ADB_SERIAL" shell 'cd /data/local/tmp/cae-wake-integration && CLASSPATH=/data/local/tmp/cae-wake-integration/cae-wake-integration.jar /system/xbin/busybox timeout -s KILL 25 /system/bin/app_process /system/bin com.xiaobai.probe.WakeIntegration init 23 /data/local/tmp/cae-wake-integration/gongzi.jet /data/local/tmp/cae-wake-integration/zaine.mp3; rc=$?; echo PROBE_EXIT=$rc'
adb -s "$ADB_SERIAL" shell 'cd /data/local/tmp/cae-wake-integration && CLASSPATH=/data/local/tmp/cae-wake-integration/cae-wake-integration.jar /system/xbin/busybox timeout -s KILL 25 /system/bin/app_process /system/bin com.xiaobai.probe.WakeIntegration capture 23 /data/local/tmp/cae-wake-integration/gongzi.jet /data/local/tmp/cae-wake-integration/zaine.mp3; rc=$?; echo PROBE_EXIT=$rc'
```

Wait for `capture_started=1` before asking the human to speak; this probe generates no readiness cue. The human then supplies the agreed wake utterances. Record callback count, `decision=accepted/prompt/cooldown/debounce`, `discarded_blocks`, `reads`, `bytes`, CAE write status, prompt timing lines, and cleanup statuses. Test in separate bounded runs: silence, ordinary speech, one wake, rapid repeated wake, wake during the prompt, wake during cooldown, and a second startup. Do not infer latency from counts. A valid acceptance requires `inputs_verified=1`, successful `CAENew` and nonzero handle, successful ALSA open/start, exact reads, successful CAE writes, an accepted callback, local prompt start, and zero invalid callbacks. I2C diagnostics must be recorded verbatim and classified separately from return codes.

At end of every run, including timeout or native error, the same parent owner must verify the probe process is absent, confirm the normal recorder/watchdog has the previously recorded state, and read back restoration. Remove only the three staged files if no unexpected files exist:

```sh
adb -s "$ADB_SERIAL" shell 'ps'
# Inspect candidate PIDs via /proc/<pid>/cmdline; ps alone may show only app_process.
adb -s "$ADB_SERIAL" shell 'rm /data/local/tmp/cae-wake-integration/cae-wake-integration.jar /data/local/tmp/cae-wake-integration/zaine.mp3 /data/local/tmp/cae-wake-integration/gongzi.jet && rmdir /data/local/tmp/cae-wake-integration'
```

Do not delete the directory if `rmdir` fails; inspect it first. This artifact is a validation probe, not a production integration or evidence of licensing portability.

MediaPlayer start-return timing is not first audible sound. STREAM_MUSIC may affect a resident visualizer; observe the face and restore baseline without sending head commands. Callback suppression is tested on host, but opaque CAE delayed internal callbacks may outlast the cooldown; verify acoustically. Host playback logs use fake event times and are not target latency evidence. Native teardown is inherited; a native block can prevent normal release until the watchdog exits. Kernel uninterruptible sleep can exceed userspace deadlines.
