# Cached volume acknowledgement integration (host verified)

Changed only LocalPlaybackEngine.java, LocalAudioService.java and the new module-api/tests/test_volume_acknowledgement.py (plus this note). No devices or deployment.

Existing behavior inspected: modular LocalAudioService uses MediaPlayer digital gain, not HardwareMixer. Legacy device/hardware/cgi-bin/mixer performs physical write/readback; do not call it or claim its result from a digital-gain completion. Existing data/prompts/vol_up.mp3 and vol_down.mp3 can be reused by Core's asset resolver.

## Parent integration

Replace the audio VOLUME send's null descriptor with an optional read-only descriptor for the appropriate existing cached prompt. Preserve current scene generation (Math.max(1, state.generation())), use a fresh normal request sequence, delta +/-1 or +/-2, and add bytes=file.length(). Example, adapted to the parent's asset resolver:

```java
Bundle value = request(LocalProtocol.VOLUME, Math.max(1, state.generation()));
value.putInt("delta", delta * 2);
try (ParcelFileDescriptor prompt = ParcelFileDescriptor.open(cachedPrompt,
        ParcelFileDescriptor.MODE_READ_ONLY)) {
    value.putLong("bytes", cachedPrompt.length());
    audio.send(value, prompt);
}
```

If the cached prompt is missing, send the ordinary VOLUME command without bytes/descriptor, once; do not retry a possibly accepted volume request. Remove CoreController's volume synthesize call entirely. Do not issue PLAY/SPEAK or bump the media generation to acknowledge volume. Correlate the audio VOLUME event independently from media lifecycle events; COMPLETED/digital_gain_applied means gain application, not prompt completion or physical mixer confirmation. FAILED/digital_gain_failed must not produce a success message.

The player applies gain first and starts the optional prompt only on success and an actual level change. This currently acknowledges DIGITAL gain; if parent instead requires physical-result ordering, defer the entire audio VOLUME request until its correlated hardware result, and send it only once. There is no separate acknowledgement-only opcode in this minimal extension. A service reset recreates the existing engine defaults; existing level persistence/session resync is outside this change.

## Bounds and semantics

Only signed-session VOLUME accepts the optional descriptor, exact stat size required, 1..1048576 bytes. One extra MediaPlayer is owned by the same main Looper, max two players. Prompt uses current user gain independent of transient media ducking; media gain, generation, position, paused/preparing state and event correlation remain untouched. Stop, scene replacement, completion, failure and close release the prompt. Replacement, duplicate/stale callbacks and the five-second overall deadline are bounded. Prompt decoding/start failures are best effort and cannot fail or complete the media request. Mute marker is honored at prompt start.

## Visualizer isolation (host verified)

MusicShow lives at `/root/fw/musicshow/src/com/xiaobai/musicshow/MusicTick.java`. It polls `AudioManager.isMusicActive()` and launches its Activity on a false-to-true transition; it does not consume audio Binder events. The acknowledgement's `STREAM_MUSIC` therefore triggered the UI despite correctly isolated generation/events.

Only `acknowledge()` now selects API19 `STREAM_NOTIFICATION`; normal local/stream media remains `STREAM_MUSIC`. No MusicShow, CoreService, ASR or head code changed. Notification routing uses the system notification volume/mute policy in addition to the existing player digital gain; physical audibility and vendor stream aliasing still require a separately authorized device check. No device actions were performed.

The new `test_visualizer` scenario was observed RED on the old code, then GREEN: idle feedback uses the notification stream, real music uses the music stream, and feedback alongside music does not reclassify or stop it. All 10 volume acknowledgement and 14 Core overlay tests pass. Shared Android doubles in `test_stream_aidl.py` and `tests/test_player_regressions.py` now expose the real notification constant. The seven stream scenarios pass with the previously documented stale capability expectation corrected in memory only.

Host build succeeded with `python3 module-api/build_provider.py --provider audio --output /root/.hermes/cache/scratch/volume-ack-visualizer-audio`. Prerequisites: Python 3, javac, Android SDK platform 19 including framework.aidl, build-tools 34.0.0 (aidl/d8/aapt/zipalign/apksigner), and player/keys/debug.keystore with its signing password. The builder requires a new output directory. API19/DEX035, v1 signature, zip alignment/integrity and source snapshot verification passed. APK SHA-256: `cbe8fa07a91cfcac98e13c901ee3a0aa3f57942644038eb516df2a08829fcdc1`; not installed.

## Verification

Observed RED for missing overlay method, descriptor rejection, and erroneous success after a failed setVolume; then GREEN. Nine new JVM tests pass (normal, paused, replacement, timeout, stop, error, mute, Binder/service integration, failed gain). Android audio provider API19/DEX035 compile test passes. Existing seven stream Binder scenarios pass when their stale capabilities==135 expectation is changed to 151 in memory only (production already advertised CAP_VOLUME before this patch). The untouched hardware Android compile test fails in D8 on its anonymous LocalHardwareService$1 class; audio callbacks use the established static listener form and pass. No physical audibility, mixing quality, or physical mixer changes claimed.
