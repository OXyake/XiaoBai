package com.xiaobai.hardware;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import com.xiaobai.module.LocalModuleService;
import com.xiaobai.module.LocalProtocol;

/** Internal display, volume readback and the single calibrated motion owner. */
public final class LocalHardwareService extends LocalModuleService {
    private SerialMotor motor;
    static final String FEEDBACK = "com.xiaobai.motor.FEEDBACK_V1";
    static final String FEEDBACK_PERMISSION = "com.xiaobai.permission.MOTOR_FEEDBACK";
    private long readerSeen = -1;
    private long motionGeneration;
    private long stopSequence;
    private boolean sessionLive;
    private long feedbackSequence;
    private final MotorFeedback.Stream feedbackStream = new MotorFeedback.Stream();
    private boolean ownerReady, maintenance, fault;
    /** Centred once per process: a service recreate (per command) is not a boot. */
    private static boolean centredThisProcess;
    private long lastTurnAt;
    private final Runnable returnCenter = new Runnable() {
        @Override public void run() {
            if (fault || maintenance || motor == null) return;
            boolean ok = motor.center();
            lastTurnAt = 0;
            Log.i("XiaobaiHardware", "MOTOR return_center ok=" + ok);
            if (!ok) latchFault("motor_write_failed");
        }
    };
    private final BroadcastReceiver feedbackReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { feedback(intent); }
    };
    /**
     * Power-off keeps the MCU powered for a moment after Android stops, and the released
     * servo head is pulled to the far-left rest position. Re-assert the calibrated centre
     * while the rail is still up, and never send STOP during shutdown.
     */
    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!Intent.ACTION_SHUTDOWN.equals(intent.getAction())) return;
            Log.i("XiaobaiHardware", "SHUTDOWN center begin");
            if (motor != null) {
                motor.cancel();
                Log.i("XiaobaiHardware", "SHUTDOWN center ok=" + motor.center());
            }
        }
    };
    private final Runnable leaseCheck = new Runnable() {
        @Override public void run() {
            if (motor != null && motor.inhibited() && !fault) latchFault("motor_transport_failed");
            if (ownerReady && SystemClock.elapsedRealtime() - readerSeen > 3000) latchFault("reader_lost");
            main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        motor = new SerialMotor();
        registerReceiver(feedbackReceiver, new IntentFilter(FEEDBACK), FEEDBACK_PERMISSION, main);
        registerReceiver(powerReceiver, new IntentFilter(Intent.ACTION_SHUTDOWN));
        main.postDelayed(leaseCheck, 1000);
        Log.i("XiaobaiHardware", "MIXER_PROBE lineout=" + readLineOut());
        Log.i("XiaobaiHardware", "VOLUME_STEP_PROBE step=" + readStep());
        syncVolumeState();
        Log.i("XiaobaiHardware", "MOTOR_CONTROL ready=true startup_ready");
        // A watchdog restart must not leave the head at the released (far-left) rest
        // position: re-assert the calibrated centre once the serial port is ready.
        // Only once per process: the core binds this service per command, and centring
        // again there pulled the head back ~1 s after every requested turn.
        if (!centredThisProcess) {
            centredThisProcess = true;
            main.postDelayed(new Runnable() {
            @Override public void run() {
                if (motor == null || fault || maintenance) {
                    Log.i("XiaobaiHardware", "MOTOR startup_center skipped fault=" + fault + " maint=" + maintenance);
                    return;
                }
                Log.i("XiaobaiHardware", "MOTOR startup_center ok=" + motor.center());
            }
        }, 900L);
        }
    }
    private void latchFault(String reason) {
        fault = true; ownerReady = false;
        if (motor != null) motor.inhibit();
        Log.i("XiaobaiHardware", "MOTOR_FAULT latched reason=" + reason);
    }
    private void feedback(Intent intent) {
        if (intent == null || !FEEDBACK.equals(intent.getAction()) || intent.getIntExtra("version", 0) != 1) return;
        long at = intent.getLongExtra("elapsed_ms", -1), now = SystemClock.elapsedRealtime();
        if (at < 0 || at > now || now - at > 2000) return;
        long sequence = intent.getLongExtra("sequence", 0);
        if (sequence > 0 && sequence <= feedbackSequence) return;
        if (sequence > 0) feedbackSequence = sequence;
        if ("reader_fault".equals(intent.getStringExtra("kind"))) { latchFault("reader_fault"); return; }
        if ("reader".equals(intent.getStringExtra("kind"))) {
            if (!intent.getBooleanExtra("tx_blocked", false)) { latchFault("vendor_writer_unblocked"); return; }
            readerSeen = now;
            if (!fault && !maintenance && motor != null && motor.endExclusive()) ownerReady = true;
            return;
        }
        if (!"rx".equals(intent.getStringExtra("kind"))) return;
        String hex = intent.getStringExtra("raw_hex");
        if (hex == null || hex.length() > 2048) return;
        Log.i("XiaobaiHardware", "MOTOR_RX raw_hex=" + hex + " elapsed_ms=" + at);
        for (MotorFeedback value : feedbackStream.accept(hex)) {
            Log.i("XiaobaiHardware", "MOTOR_FEEDBACK code=" + value.raw + " coarse_preset=" + value.preset
                    + " protection=" + value.protection + " precision_degrees=unknown");
            if (value.protection || value.preset == 0 || value.preset > 3)
                latchFault("mcu_protection_or_unknown_state");
        }
    }
    /** Signature-protected, non-moving maintenance controls; no raw/calibration API. */
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (motor == null) return START_NOT_STICKY;
        String action = intent == null ? null : intent.getAction();
        if ("com.xiaobai.hardware.CONTROL_HOLD".equals(action)) {
            maintenance = true; ownerReady = false; motor.beginExclusive();
        } else if ("com.xiaobai.hardware.CONTROL_RELEASE".equals(action) && !fault) {
            maintenance = false;
            ownerReady = readerSeen >= 0 && SystemClock.elapsedRealtime() - readerSeen <= 3000 && motor.endExclusive();
        }
        Log.i("XiaobaiHardware", "MOTOR_CONTROL ready=" + ownerReady + " maintenance=" + maintenance
                + " fault=" + fault + " status_no_motion");
        return START_NOT_STICKY;
    }
    @Override protected String serviceAction() { return LocalProtocol.HARDWARE_SERVICE; }
    @Override protected void sessionOpened() {
        sessionLive = true; motionGeneration = 0; stopSequence = 0;
    }
    @Override protected void sessionInvalidated() { sessionLive = false; if (motor != null) motor.cancel(); }
    @Override protected synchronized void commandBoundary(Bundle request) {
        long incoming = request.getLong("generation", 0);
        if (incoming > motionGeneration || request.getInt("op") == LocalProtocol.STOP) {
            if (motor != null) motor.cancel();
            motionGeneration = Math.max(motionGeneration, incoming);
        }
        if (request.getInt("op") == LocalProtocol.STOP) stopSequence = request.getLong("sequence", 0);
    }
    @Override protected int moduleCapabilities() {
        return LocalProtocol.CAP_FACE | LocalProtocol.CAP_VOLUME
                | LocalProtocol.CAP_SCENE_MODE | LocalProtocol.CAP_MOTION | LocalProtocol.CAP_ATTENTION_FACE;
    }
    @Override protected boolean validate(Bundle request, ParcelFileDescriptor audio) {
        if (audio != null) return false;
        if (request.getInt("op") == LocalProtocol.SCENE) {
            String cue = request.getString("motion_cue");
            String attention = request.getString("text");
            if (attention != null && (!("listening".equals(attention) && request.getInt("face") == 136
                    || "thinking".equals(attention) && request.getInt("face") == 141)
                    || !"hold".equals(cue) || !"idle".equals(request.getString("scene_mode")))) return false;
            return LocalProtocol.face(request.getInt("face", 0))
                    && SceneActivity.validMode(request.getString("scene_mode"))
                    && (cue == null || "hold".equals(cue) || "gentle_sway".equals(cue)
                        || "turn_center".equals(cue) || "turn_left".equals(cue) || "turn_right".equals(cue));
        }
        if (request.getInt("op") == LocalProtocol.STOP) return true;
        int delta = request.getInt("delta", 0);
        if (request.getInt("op") != LocalProtocol.VOLUME) return false;
        // Absolute requests carry target 1..15; relative ones carry delta ±1..2.
        if (request.get("target") != null) {
            int target = request.getInt("target", 0);
            // -1 is the read-only probe the core sends right after binding.
            if (target == -1) return true;
            return target >= 1 && target <= 15;
        }
        return Math.abs(delta) >= 1 && Math.abs(delta) <= 2;
    }
    private final Runnable volumeReassert = new Runnable() {
        @Override public void run() {
            int live = readLineOut();
            if (live != LINEOUT_MAX) return;
            int persisted = readInt(LINEOUT_FILE);
            // Amp enable / audio-route switches reset line-out to its ceiling. Re-assert
            // the user's level right after a scene or motor command instead of waiting
            // for the next service restart (that left a 2s window at maximum volume).
            if (persisted >= LINEOUT_FLOOR && persisted < LINEOUT_MAX && writeLineOut(persisted)) {
                writeMaster(persisted);
                persistStep(stepFromLineout(persisted));
                Log.i("XiaobaiHardware", "VOLUME_REASSERT lineout=" + persisted);
            }
        }
    };
    private void reassertVolumeSoon() {
        main.removeCallbacks(volumeReassert);
        main.postDelayed(volumeReassert, 300L);
        main.postDelayed(volumeReassert, 1200L);
        main.postDelayed(volumeReassert, 2600L);
    }
    @Override protected synchronized void execute(Bundle request, ParcelFileDescriptor audio) {
        if (!sessionLive || request.getLong("generation", 0) < motionGeneration
                || request.getLong("sequence", 0) < stopSequence) {
            // A silent return here looks exactly like "音量命令没反应"; say why instead.
            Log.i("XiaobaiHardware", "DROP op=" + request.getInt("op", 0)
                    + " gen=" + request.getLong("generation", 0) + " motionGen=" + motionGeneration
                    + " seq=" + request.getLong("sequence", 0) + " stopSeq=" + stopSequence
                    + " live=" + sessionLive);
            return;
        }
        if (request.getInt("op") == LocalProtocol.STOP) {
            if (motor != null) motor.cancel();
            publish(request, LocalProtocol.COMPLETED, "motor_cancel_no_recenter");
        } else if (request.getInt("op") == LocalProtocol.SCENE) {
            reassertVolumeSoon();
            String sceneMode = request.getString("scene_mode");

            String attention = request.getString("text");
            boolean musicUi = musicShowInstalled() && musicActive();
            if ("music".equals(sceneMode) && musicShowInstalled()) {
                // Music mode owns the panel: the spectrum activity paints the vinyl + bars.
                // Re-fronting the face here is what used to hide it after ~1.5s.
                SceneActivity.closeScene();
            } else if (musicUi && !"speech".equals(sceneMode)) {
                // While music plays, background idle/listening/thinking must not steal the
                // panel; only an actual spoken reply may take the screen.
                Log.i("XiaobaiHardware", "SCENE_SKIP mode=" + sceneMode + " music_active=true");
            } else {
                SceneActivity.show(this, request.getInt("face"), attention != null ? attention : sceneMode);
            }
            executeMotion(request.getString("motion_cue"));
            // A controlled turn is temporary; holdTurn() owns the 8s hold, so this backstop
            // must not shorten it.
            if (lastTurnAt != 0 && "idle".equals(request.getString("scene_mode"))
                    && SystemClock.elapsedRealtime() - lastTurnAt > TURN_HOLD_MS) {
                lastTurnAt = 0;
                main.removeCallbacks(returnCenter);
                main.postDelayed(returnCenter, 700L);
            }
            publish(request, LocalProtocol.COMPLETED, "internal_display_requested");
        } else {
            AudioManager manager = (AudioManager)getSystemService(AUDIO_SERVICE);
            if (manager == null) { publish(request, LocalProtocol.FAILED, "audio_service_missing"); return; }
            // A pure read: the core seeds its estimate from the gain we actually persisted,
            // so the first "大一点" after a reinstall cannot move the wrong way.
            if (request.getInt("target", 1) < 0) {
                int known = readStep();
                if (known < 0) { int line = readInt(LINEOUT_FILE); known = line < 0 ? 6 : stepFromLineout(line); }
                request.putInt("step", known);
                publish(request, LocalProtocol.COMPLETED, "volume_query");
                return;
            }
            int maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            boolean absolute = request.get("target") != null;
            int desired;
            if (absolute) {
                // Exact level: no notch quantisation, so "音量调到8" really means 8.
                desired = Math.max(VOLUME_FLOOR, Math.min(maximum, request.getInt("target")));
            } else {
                int before = manager.getStreamVolume(AudioManager.STREAM_MUSIC);
                desired = Math.max(VOLUME_FLOOR, Math.min(maximum, before + request.getInt("delta") * Math.max(1, maximum / 5)));
            }
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, desired, 0);
            // Never leave the stream muted: at zero the robot cannot be recovered by voice.
            try { manager.setStreamMute(AudioManager.STREAM_MUSIC, false); } catch (RuntimeException ignored) { }
            // Replies play on STREAM_NOTIFICATION (so MusicShow does not mistake a sentence for
            // a song). That stream used to keep a fixed volume, which left the voice at one
            // loudness while music followed the knob; keep it on the same fraction of its range.
            int noteMax = Math.max(1, manager.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION));
            int note = Math.max(1, Math.min(noteMax, Math.round(desired * (float)noteMax / Math.max(1, maximum))));
            manager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, note, 0);
            try { manager.setStreamMute(AudioManager.STREAM_NOTIFICATION, false); } catch (RuntimeException ignored) { }
            // Android stream volume is a software value; the codec line-out gain is what the
            // speaker actually hears, and it sits at its ceiling by default. Move both by the
            // same step, so one spoken command is one audible step.
            boolean streamOk = manager.getStreamVolume(AudioManager.STREAM_MUSIC) == desired
                    && manager.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == note;
            int lineout = absolute ? setLineOut(desired) : moveLineOut(request.getInt("delta"));
            boolean loudOk = lineout >= 0;
            int step = absolute ? desired : stepFromLineout(lineout);
            if (loudOk) {
                writeMaster(lineout);
                persistStep(step);
                persistInt(LINEOUT_FILE, lineout);
            }
            // The core keeps its own estimate for the next "大一点"; it can only be honest if
            // the gained step comes back on the ack (AudioManager reads 15 while line-out is 9).
            request.putInt("step", loudOk ? step : -1);
            Log.i("XiaobaiHardware", "VOLUME_APPLY target=" + request.getInt("target", 0)
                    + " step=" + step + " lineout=" + lineout + " stream=" + streamOk + " loud=" + loudOk);
            publish(request, streamOk && loudOk ? LocalProtocol.COMPLETED : LocalProtocol.FAILED,
                    loudOk ? "stream_and_codec_lineout_readback" : "stream_readback_only_lineout_failed");
            reassertVolumeSoon();
        }
    }
    /** ALSA control 9 is the codec "Lineout volume control" (0..31): writable and persistent. */
    private static final int LINEOUT_CONTROL = 9, LINEOUT_MAX = 31;
    /** ALSA control 0 is "Master Playback Volume" (0..63): the panel mixer writes it too. */
    private static final int MASTER_CONTROL = 0, MASTER_MAX = 63;
    /** Step 3/15 maps to line-out 6: the quietest gain that is still audible, never silence. */
    private static final int LINEOUT_FLOOR = 6, VOLUME_FLOOR = 3;

    /**
     * Step the codec line-out gain by the same number of fifths the stream volume steps.
     * The step starts from the value this app last wrote (persisted) instead of a live mixer
     * read: the codec control can hand back a stale cached value mid-command, which would
     * silently shift a spoken step onto the wrong baseline.
     * @return the value now in the control, or -1 when it could not be read or written.
     */
    private int moveLineOut(int delta) {
        int persisted = readInt(LINEOUT_FILE);
        int current = readLineOut();
        // Amp enable / audio-route reconfig silently slams line-out back to its ceiling.
        // That reset is not the user's level: if the live control jumped to max while our
        // own record says quieter, keep the record as the baseline instead of stepping
        // down from 31 (which is how "声音小一点" used to get LOUDER).
        if (current == LINEOUT_MAX && persisted >= LINEOUT_FLOOR && persisted < LINEOUT_MAX) {
            current = persisted;
            Log.i("XiaobaiHardware", "VOLUME_STEP ignores route reset live=31 baseline=" + persisted);
        } else if (current < LINEOUT_FLOOR || current > LINEOUT_MAX) {
            // The 8080 panel writes the same control, so a panel change must become the
            // baseline for the next spoken step; fall back to our record when unreadable.
            current = persisted;
            if (current < LINEOUT_FLOOR || current > LINEOUT_MAX) return -1;
        }
        persistInt(LINEOUT_FILE, current);
        int next = Math.max(LINEOUT_FLOOR, Math.min(LINEOUT_MAX, current + delta * Math.max(1, LINEOUT_MAX / 5)));
        if (!writeLineOut(next)) return -1;
        writeMaster(next);
        persistInt(LINEOUT_FILE, next);
        return next;
    }

    /** File holding the line-out value this app last wrote, so steps never depend on a live mixer read. */
    private static final String LINEOUT_FILE = "volume_lineout";

    /** Adopt whatever is actually in the control (shell write or boot profile) as our own starting state. */
    private void syncVolumeState() {
        int live = readLineOut();
        if (live < 0) return;
        int persisted = readInt(LINEOUT_FILE);
        // Amp enable / audio-route changes can silently reset line-out to its ceiling.
        // Do not adopt that reset as the user's chosen level: restore our own last
        // value when the live control jumped to max while we had a quieter step.
        if (live == LINEOUT_MAX && persisted >= LINEOUT_FLOOR && persisted < LINEOUT_MAX) {
            writeLineOut(persisted);
            writeMaster(persisted);
            persistStep(stepFromLineout(persisted));
            Log.i("XiaobaiHardware", "VOLUME_STATE kept persisted lineout=" + persisted
                    + " (live was " + live + ")");
            return;
        }
        persistInt(LINEOUT_FILE, live);
        persistStep(stepFromLineout(live));
        Log.i("XiaobaiHardware", "VOLUME_STATE synced lineout=" + live + " step=" + stepFromLineout(live));
    }

    private void persistInt(String name, int value) {
        try {
            FileOutputStream out = new FileOutputStream(new File(getFilesDir(), name));
            try { out.write(Integer.toString(value).getBytes("UTF-8")); }
            finally { out.close(); }
            Log.i("XiaobaiHardware", "VOLUME_STATE persisted " + name + "=" + value);
        } catch (Exception e) {
            Log.i("XiaobaiHardware", "VOLUME_STATE persist failed " + name + ": " + e);
        }
    }

    private int readInt(String name) {
        try {
            File file = new File(getFilesDir(), name);
            if (!file.exists()) return -1;
            BufferedReader reader = new BufferedReader(new FileReader(file));
            try { return Integer.parseInt(reader.readLine().trim()); }
            finally { reader.close(); }
        } catch (Exception e) { return -1; }
    }

    /** File in this app's own directory holding the last requested volume step (0..15). */
    private static final String STEP_FILE = "volume_step";

    /** The boot mixer profile maps step -> lineout as step*31/15; invert it, rounding to the nearest step. */
    private static int stepFromLineout(int lineout) {
        return Math.max(0, Math.min(15, Math.round(lineout * 15f / LINEOUT_MAX)));
    }

    /** Remember the chosen step so the boot mixer profile restores the same loudness after a reboot. */
    private void persistStep(int step) {
        try {
            FileOutputStream out = new FileOutputStream(new File(getFilesDir(), STEP_FILE));
            try { out.write(Integer.toString(step).getBytes("UTF-8")); }
            finally { out.close(); }
            Log.i("XiaobaiHardware", "VOLUME_STEP persisted step=" + step);
        } catch (Exception e) {
            Log.i("XiaobaiHardware", "VOLUME_STEP persist failed: " + e);
        }
    }

    private int readStep() {
        try {
            File file = new File(getFilesDir(), STEP_FILE);
            if (!file.exists()) return -1;
            BufferedReader reader = new BufferedReader(new FileReader(file));
            try {
                return Math.max(0, Math.min(15, Integer.parseInt(reader.readLine().trim())));
            } finally { reader.close(); }
        } catch (Exception e) { return -1; }
    }

    private int readLineOut() {
        String out = runMixer("/system/bin/tinymix", "9");
        if (out == null) return -1;
        for (String field : out.split("[\\s:,()]+")) {
            try {
                int v = Integer.parseInt(field.trim());
                if (v >= 0 && v <= LINEOUT_MAX) return v;
            } catch (NumberFormatException ignored) { }
        }
        return -1;
    }

    private boolean writeLineOut(int value) {
        return runMixer("/system/bin/tinymix", "9", Integer.toString(value)) != null;
    }

    /**
     * The 8080 panel mixer and the voice path must write the same pair of controls.
     * Writing only line-out left master at its old value, so the panel saw "drift",
     * rewrote both, and the volume jumped under the user's feet.
     * @return the master value now in the control (-1 when unreadable/unwritable).
     */
    private int writeMaster(int lineout) {
        int master = Math.max(0, Math.min(MASTER_MAX, Math.round(lineout * MASTER_MAX / (float)LINEOUT_MAX)));
        if (runMixer("/system/bin/tinymix", Integer.toString(MASTER_CONTROL), Integer.toString(master)) == null) return -1;
        return master;
    }

    /** Absolute map: target 3..15 -> line-out 6..31 (the same scale the boot profile uses). */
    private int setLineOut(int target) {
        int lineout = Math.max(LINEOUT_FLOOR, Math.min(LINEOUT_MAX,
                Math.round(target * LINEOUT_MAX / 15f)));
        return writeLineOut(lineout) ? lineout : -1;
    }

    /** Run a mixer applet; the first integer in its output is the value read back. */
    private String runMixer(String... command) {
        Process process = null;
        try {
            process = Runtime.getRuntime().exec(command);
            int code = process.waitFor();
            String out = readFully(process.getInputStream());
            String err = readFully(process.getErrorStream());
            Log.i("XiaobaiHardware", "MIXER arg=" + command[command.length - 1] + " code=" + code
                    + " out=" + (out == null ? "null" : out.trim())
                    + " err=" + (err == null ? "null" : err.trim()));
            return out;
        } catch (Exception e) {
            Log.i("XiaobaiHardware", "MIXER exec failed: " + e);
            return null;
        } finally {
            if (process != null) process.destroy();
        }
    }

    private static String readFully(java.io.InputStream in) {
        if (in == null) return null;
        StringBuilder text = new StringBuilder();
        try {
            byte[] buffer = new byte[256];
            int read;
            while ((read = in.read(buffer)) > 0) text.append(new String(buffer, 0, read));
        } catch (java.io.IOException ignored) {
            return null;
        }
        return text.toString();
    }

    /** Only normal gesture completion returns center; stop/fault/cleanup never does. */
    private void executeMotion(String cue) {
        if (motor == null || cue == null) return;
        if (!("turn_center".equals(cue) || "turn_left".equals(cue) || "turn_right".equals(cue))) return;
        if (fault || maintenance) {
            Log.i("XiaobaiHardware", "MOTOR blocked fault_or_maintenance cue=" + cue); return;
        }
        if ("turn_center".equals(cue)) {
            boolean ok = motor.center();
            Log.i("XiaobaiHardware", "MOTOR center ok=" + ok);
            if (!ok) latchFault("motor_write_failed");
        } else if ("gentle_sway".equals(cue)) {
            // Music start/resume used to sweep the head; the user does not want
            // any head movement on playback, so gentle_sway is now display-only.
            Log.i("XiaobaiHardware", "MOTOR sweep skipped (display only)");
        } else if ("turn_left".equals(cue)) {
            boolean ok = motor.look(SerialMotor.LEVEL_LEFT);
            Log.i("XiaobaiHardware", "MOTOR look_left write_ok=" + ok);
            if (ok) { lastTurnAt = SystemClock.elapsedRealtime(); holdTurn(); }
            if (!ok) latchFault("motor_write_failed");
        } else if ("turn_right".equals(cue)) {
            boolean ok = motor.look(SerialMotor.LEVEL_RIGHT);
            Log.i("XiaobaiHardware", "MOTOR look_right write_ok=" + ok);
            if (ok) { lastTurnAt = SystemClock.elapsedRealtime(); holdTurn(); }
            if (!ok) latchFault("motor_write_failed");
        }
    }
    /**
     * A turned head must stay turned long enough to be seen. The old idle branch returned
     * to centre about 2s after the turn, which read as "nothing happened"; hold for a full
     * interaction window instead.
     */
    private static final long TURN_HOLD_MS = 8000L;
    private void holdTurn() {
        main.removeCallbacks(returnCenter);
        main.postDelayed(returnCenter, TURN_HOLD_MS);
    }
    @Override protected void resetOutput() {
        if (motor != null) motor.cancel();
        main.removeCallbacks(returnCenter); lastTurnAt = 0;
        SceneActivity.closeScene();
    }
    /** Whether music is actually playing right now (the panel should stay with the spectrum UI). */
    private boolean musicActive() {
        try {
            return ((AudioManager)getSystemService(AUDIO_SERVICE)).isMusicActive();
        } catch (RuntimeException e) { return false; }
    }
    /** Whether the optional spectrum app is installed; without it the face stays owner. */
    private boolean musicShowInstalled() {
        try {
            getPackageManager().getPackageInfo("com.xiaobai.musicshow", 0);
            return true;
        } catch (Exception e) { return false; }
    }
    @Override public void onDestroy() {
        main.removeCallbacks(leaseCheck);
        main.removeCallbacks(volumeReassert);
        unregisterReceiver(feedbackReceiver);
        try { unregisterReceiver(powerReceiver); } catch (RuntimeException ignored) { }
        // Reboot/service-kill teardown must not send STOP: releasing the driver drops the
        // holding torque and the head is pulled to the far-left rest position.
        if (motor != null) motor.park();
        super.onDestroy();
    }
}
