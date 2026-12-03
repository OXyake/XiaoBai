package com.xiaobai.hardware;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import com.xiaobai.module.LocalProtocol;
import java.lang.ref.WeakReference;

/** Internal decorative animation only; scene mode never authorizes actuation. */
public final class SceneActivity extends Activity implements View.OnLongClickListener {
    // All accesses are on the local main owner, including service resetOutput().
    private static long revision;
    private static WeakReference<SceneActivity> current;
    private FaceView face;
    private boolean closed;
    /** Live playback level (0..255) broadcast by the spectrum service. */
    static final String ACTION_LEVEL = "com.xiaobai.face.level";
    private BroadcastReceiver levelReceiver;
    private int audioLevel = -1;
    private long levelAt;

    static boolean validMode(String mode) {
        return mode == null || "music".equals(mode) || "speech".equals(mode)
                || "paused".equals(mode) || "idle".equals(mode)
                || "listening".equals(mode) || "thinking".equals(mode);
    }
    static void show(Context context, int value) { show(context, value, null); }
    static void show(Context context, int value, String mode) {
        if (!LocalProtocol.face(value) || !validMode(mode)) return;
        Intent intent = new Intent(context, SceneActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("face", value);
        if (mode != null) intent.putExtra("scene_mode", mode);
        intent.putExtra("scene_revision", ++revision);
        context.startActivity(intent);
    }
    static void closeScene() {
        revision++; // Retire even an Activity launch queued before client death.
        SceneActivity activity = current == null ? null : current.get();
        if (activity != null) activity.close();
        current = null;
    }
    private void close() {
        closed = true;
        if (face != null) face.setActive(false);
        finish();
        // No window slide: the face must never appear to travel across the panel.
        overridePendingTransition(0, 0);
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        overridePendingTransition(0, 0);
        face = new FaceView(this);
        face.setKeepScreenOn(true);
        face.setContentDescription("公子小哥面部表情；长按返回本地首页");
        face.setOnLongClickListener(this);
        setContentView(face);
        current = new WeakReference<SceneActivity>(this);
        levelReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                audioLevel = intent.getIntExtra("level", -1);
                levelAt = SystemClock.uptimeMillis();
            }
        };
        try { registerReceiver(levelReceiver, new IntentFilter(ACTION_LEVEL)); }
        catch (RuntimeException e) { levelReceiver = null; }
        update(getIntent());
    }
    @Override public boolean onLongClick(View view) {
        // Hand over to the core's settings console instead of closing the panel;
        // the console hands the foreground back on exit.
        try {
            Intent console = new Intent();
            console.setClassName("com.xiaobai.core", "com.xiaobai.core.CoreActivity");
            console.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            console.putExtra("console", true);
            startActivity(console);
            return true;
        } catch (Throwable t) {
            close();
            return true;
        }
    }
    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Do not store a retired intent: configuration recreation must not replay it.
        // A live re-select (or the watchdog re-front) carries no revision at all: it is
        // accepted, not rejected, otherwise the face could never change on the panel.
        if (intent != null && !closed) {
            long requested = intent.getLongExtra("scene_revision", -1L);
            if (requested >= 0L && requested != SceneActivity.revision) { close(); return; }
            setIntent(intent); update(intent);
        }
    }
    /** Last painted scene: a recreation must never flash an empty panel. */
    private static int lastFace = 102;
    private static String lastMode = "idle";
    private void update(Intent intent) {
        if (intent == null) { face.select(lastFace, lastMode); return; }
        // A bare re-front (e.g. the watchdog recovering this surface) carries no
        // scene_revision; keep the painted face instead of closing immediately.
        if (intent.hasExtra("scene_revision")
                && intent.getLongExtra("scene_revision", -1) != revision) { face.select(lastFace, lastMode); return; }
        int value = intent.getIntExtra("face", 102);
        String mode = intent.getStringExtra("scene_mode");
        if (!LocalProtocol.face(value) || !validMode(mode)) {
            // A blank panel reads as a crash: fall back to the last painted face instead.
            face.select(lastFace, lastMode);
            return;
        }
        lastFace = value; lastMode = mode == null ? (value == 1003 ? "speech" : "idle") : mode;
        // Old clients select speech by face1003; an explicit mode always wins.
        face.select(value, lastMode);
        applyPower(value == 130);
    }
    /**
     * Face 130 is the sleeping face. Sleeping means a dim panel, not a black one: the
     * owner has to be able to tell "asleep" from "switched off" at a glance, so the
     * screen stays on at a low brightness and the sleeping face remains visible.
     * Dimming needs no privileged permission, and the core restores full brightness by
     * sending any other face.
     */
    private static final float SLEEP_BRIGHTNESS = 0.06f;
    @SuppressWarnings("deprecation") // API 19 has no non-deprecated way to wake the panel.
    private void applyPower(boolean sleeping) {
        if (face == null) return;
        face.setKeepScreenOn(true);
        android.view.WindowManager.LayoutParams attributes = getWindow().getAttributes();
        attributes.screenBrightness = sleeping
                ? SLEEP_BRIGHTNESS : android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(attributes);
        android.util.Log.i("XiaobaiHardware", "PANEL_POWER sleeping=" + sleeping
                + " brightness=" + attributes.screenBrightness);
        if (sleeping) {
            releaseWake();
            return;
        }
        // After the system's own timeout the display is really off, and a brightness
        // attribute cannot light it again: take a short full wake lock for the wake word.
        android.os.PowerManager power = (android.os.PowerManager)getSystemService(POWER_SERVICE);
        if (power != null && !power.isScreenOn()) {
            releaseWake();
            wake = power.newWakeLock(android.os.PowerManager.FULL_WAKE_LOCK
                    | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "xiaobai:panel-wake");
            wake.acquire(8000L);
        }
    }
    private android.os.PowerManager.WakeLock wake;
    private void releaseWake() {
        if (wake == null) return;
        try { if (wake.isHeld()) wake.release(); } catch (RuntimeException ignored) { }
        wake = null;
    }
    @Override protected void onResume() { super.onResume(); if (!closed) face.setActive(true); }
    @Override protected void onPause() { face.setActive(false); super.onPause(); }
    @Override protected void onDestroy() {
        face.setActive(false);
        releaseWake();
        if (levelReceiver != null) {
            try { unregisterReceiver(levelReceiver); } catch (RuntimeException ignored) { }
            levelReceiver = null;
        }
        if (current != null && current.get() == this) current = null;
        super.onDestroy();
    }

    /**
     * One face redrawn in place. Every expression is a parameter set (eye shape, brow angle,
     * mouth curve, blush, marks), and a change morphs the same sketch to the new set — no
     * translation of the whole drawing, so nothing ever looks like a sliding page.
     */
    private static final class FaceView extends View {
        private static final long FRAME_MS = 50L; // At most 20 decorative frames/s.
        private static final long MORPH_MS = 260L;

        /** Continuous expression parameters; -1..1 angles are radians fractions of the eye box. */
        static final class Look {
            float eyeOpen = 1f;      // 0 closed .. 1 open .. 1.2 wide
            float eyeRound = 1f;     // 1 oval, 0 flat line
            float browL, browR;      // inner-end vertical offset, -1 down .. 1 up
            float browY;             // overall brow lift
            float mouthCurve;        // -1 frown .. 1 big smile
            float mouthOpen;         // 0 closed .. 1 wide
            float mouthWidth = 1f;
            float pupilX, pupilY;    // gaze offset in eye radii
            float blush, tear, mark; // 0..1 accents
            int look;                // accent kind: 0 none, 1 anger, 2 sweat, 3 question,
                                     // 4 hearts, 5 dots, 6 zzz
            int color = 0xFF00FFFF;

            Look copy() {
                Look o = new Look();
                o.eyeOpen = eyeOpen; o.eyeRound = eyeRound;
                o.browL = browL; o.browR = browR; o.browY = browY;
                o.mouthCurve = mouthCurve; o.mouthOpen = mouthOpen; o.mouthWidth = mouthWidth;
                o.pupilX = pupilX; o.pupilY = pupilY;
                o.blush = blush; o.tear = tear; o.mark = mark;
                o.look = look; o.color = color;
                return o;
            }
            void copyFrom(Look o) {
                eyeOpen = o.eyeOpen; eyeRound = o.eyeRound;
                browL = o.browL; browR = o.browR; browY = o.browY;
                mouthCurve = o.mouthCurve; mouthOpen = o.mouthOpen; mouthWidth = o.mouthWidth;
                pupilX = o.pupilX; pupilY = o.pupilY;
                blush = o.blush; tear = o.tear; mark = o.mark;
                look = o.look; color = o.color;
            }
            void blend(Look a, Look b, float t) {
                eyeOpen = a.eyeOpen + (b.eyeOpen - a.eyeOpen) * t;
                eyeRound = a.eyeRound + (b.eyeRound - a.eyeRound) * t;
                browL = a.browL + (b.browL - a.browL) * t;
                browR = a.browR + (b.browR - a.browR) * t;
                browY = a.browY + (b.browY - a.browY) * t;
                mouthCurve = a.mouthCurve + (b.mouthCurve - a.mouthCurve) * t;
                mouthOpen = a.mouthOpen + (b.mouthOpen - a.mouthOpen) * t;
                mouthWidth = a.mouthWidth + (b.mouthWidth - a.mouthWidth) * t;
                pupilX = a.pupilX + (b.pupilX - a.pupilX) * t;
                pupilY = a.pupilY + (b.pupilY - a.pupilY) * t;
                blush = a.blush + (b.blush - a.blush) * t;
                tear = a.tear + (b.tear - a.tear) * t;
                mark = a.mark + (b.mark - a.mark) * t;
                look = t < .5f ? a.look : b.look;
                // Colour cross-fades channel-wise so angry/love tints never flicker.
                int ca = a.color, cb = b.color;
                int r = (int)(((ca >> 16) & 255) + (((cb >> 16) & 255) - ((ca >> 16) & 255)) * t);
                int g = (int)(((ca >> 8) & 255) + (((cb >> 8) & 255) - ((ca >> 8) & 255)) * t);
                int bl = (int)((ca & 255) + ((cb & 255) - (ca & 255)) * t);
                color = Color.rgb(r, g, bl);
            }
        }

        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF bounds = new RectF();
        final Path path = new Path();
        int value = 102;
        String mode = "idle";
        boolean active, visible = true, drawn;
        long startedAt;
        FrameTask frameTask;

        final Look shown = new Look();
        final Look from = new Look();
        final Look target = new Look();
        long morphAt;
        long nextBlink, blinkUntil;
        /** False until the first real frame: a fresh surface must never fade in from nothing. */
        boolean painted;

        final SceneActivity host;
        FaceView(SceneActivity host) { super(host); this.host = host; }

        private boolean animated() {
            // Contract: speech/music/listening/thinking animate; idle/paused are still.
            return "music".equals(mode) || "speech".equals(mode)
                    || "listening".equals(mode) || "thinking".equals(mode);
        }
        void select(int expression, String sceneMode) {
            stopFrames();
            from.copyFrom(shown);
            lookFor(expression, target);
            value = expression; mode = sceneMode;
            startedAt = SystemClock.uptimeMillis();
            nextBlink = startedAt + 1400L + (long)(Math.random() * 1200L);
            // A still mode draws one frame only, so it must land on the target at once.
            // The first frame on a fresh surface also lands at once: fading in from an
            // empty sketch is what read as a black panel while the head was turning.
            morphAt = (!painted || !animated()) ? startedAt - MORPH_MS - 1L : startedAt;
            drawn = false;
            android.util.Log.i("XiaobaiHardware", "FACE_SELECT face=" + expression + " mode=" + sceneMode
                    + " painted=" + painted + " active=" + active + " visible=" + visible
                    + " attached=" + (getWindowToken() != null));
            invalidate(); schedule();
        }
        void setActive(boolean enabled) {
            active = enabled;
            stopFrames();
            if (enabled) { invalidate(); schedule(); }
        }
        private void stopFrames() {
            if (frameTask != null) removeCallbacks(frameTask);
            frameTask = null;
        }
        private void schedule() {
            if (active && visible && animated() && frameTask == null) {
                frameTask = new FrameTask(this);
                if (!postDelayed(frameTask, FRAME_MS)) frameTask = null;
            }
        }
        @Override protected void onDetachedFromWindow() { setActive(false); super.onDetachedFromWindow(); }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            visible = visibility == View.VISIBLE;
            stopFrames(); schedule();
        }
        private static final class FrameTask implements Runnable {
            final FaceView owner;
            FrameTask(FaceView owner) { this.owner = owner; }
            @Override public void run() {
                if (owner.frameTask != this) return;
                owner.frameTask = null;
                if (!owner.active || !owner.visible || !owner.animated()) return;
                owner.invalidate(); owner.schedule();
            }
        }

        /** Expression table: every rung of the vendor face set gets a distinct sketch. */
        static void lookFor(int face, Look l) {
            l.eyeOpen = 1f; l.eyeRound = 1f; l.browL = 0f; l.browR = 0f; l.browY = 0f;
            l.mouthCurve = .35f; l.mouthOpen = 0f; l.mouthWidth = 1f;
            l.pupilX = 0f; l.pupilY = 0f;
            l.blush = 0f; l.tear = 0f; l.mark = 0f; l.look = 0; l.color = 0xFF00FFFF;
            switch (face) {
                case 104: // happy
                    l.eyeOpen = .55f; l.eyeRound = .2f; l.browY = .25f;
                    l.mouthCurve = .95f; l.mouthOpen = .22f; l.mouthWidth = 1.1f;
                    l.blush = .5f; break;
                case 106: // sad
                    l.eyeOpen = .9f; l.browL = .8f; l.browR = .8f;
                    l.mouthCurve = -.7f; l.tear = 1f; l.look = 2; l.color = 0xFF64B5F6; break;
                case 118: // angry
                    l.eyeOpen = .72f; l.eyeRound = .7f; l.browL = -1f; l.browR = -1f;
                    l.mouthCurve = -.55f; l.mark = 1f; l.look = 1; l.color = 0xFFFF7043; break;
                case 119: // surprised
                    l.eyeOpen = 1.2f; l.browY = .8f;
                    l.mouthOpen = .55f; l.mouthCurve = 0f; l.mouthWidth = .7f; break;
                case 120: // confused
                    l.eyeOpen = .95f; l.browL = .6f; l.browR = -.5f;
                    l.mouthCurve = -.12f; l.pupilX = .5f; l.pupilY = -.4f;
                    l.mark = 1f; l.look = 3; break;
                case 135: // love
                    l.eyeOpen = 1f; l.look = 4; l.mouthCurve = .8f; l.mouthOpen = .15f;
                    l.blush = 1f; l.color = 0xFFFF5FD2; break;
                case 136: // listening
                    l.eyeOpen = 1.08f; l.browY = .18f; l.mouthCurve = .3f; break;
                case 137: // wink: right eye is shut by the draw loop, so the left one must
                          // stay wide open — a half-shut left eye left the panel black.
                    l.eyeOpen = 1.05f; l.eyeRound = 1f; l.mouthCurve = .85f; l.mouthOpen = .12f;
                    l.blush = .35f; break;
                case 139: // speechless
                    l.eyeOpen = .35f; l.eyeRound = .1f; l.browL = -.25f; l.browR = -.25f;
                    l.mouthCurve = -.05f; l.mouthWidth = .55f; l.look = 5; break;
                case 140: // broke / poor
                    l.eyeOpen = .7f; l.browL = .7f; l.browR = .7f; l.mouthCurve = -.35f;
                    l.tear = .6f; l.look = 2; l.color = 0xFF9E9E9E; break;
                case 141: // thinking
                    l.eyeOpen = .95f; l.browL = .35f; l.browR = -.3f;
                    l.pupilX = .55f; l.pupilY = -.55f; l.mouthCurve = .05f;
                    l.mark = .7f; l.look = 3; break;
                case 101: // laughing
                    l.eyeOpen = .3f; l.eyeRound = .1f; l.browY = .35f;
                    l.mouthCurve = 1f; l.mouthOpen = .4f; l.mouthWidth = 1.2f;
                    l.blush = .7f; break;
                case 103: // smug
                    l.eyeOpen = .75f; l.browL = .7f; l.browR = -.35f;
                    l.mouthCurve = .6f; l.mouthWidth = .9f; l.pupilX = .45f; break;
                case 121: // sad (no tears)
                    l.eyeOpen = .85f; l.eyeRound = .9f; l.browL = .75f; l.browR = .75f;
                    l.mouthCurve = -.55f; l.mouthWidth = .9f; l.look = 2;
                    l.color = 0xFF7FB3D5; break;
                case 122: // rain
                    l.eyeOpen = .9f; l.browL = .3f; l.browR = .3f;
                    l.mouthCurve = -.25f; l.mouthWidth = .85f; l.mark = 1f; l.look = 8;
                    l.color = 0xFF90A4AE; break;
                case 130: // asleep
                    l.eyeOpen = .05f; l.browY = -.2f; l.mouthCurve = .05f;
                    l.mouthWidth = .6f; l.mark = 1f; l.look = 6; break;
                case 133: // cheering
                    l.eyeOpen = .5f; l.eyeRound = .85f; l.browY = .6f;
                    l.mouthCurve = .9f; l.mouthOpen = .5f; l.mouthWidth = 1.25f;
                    l.mark = 1f; l.look = 7; break;
                case 1003: // speaking (legacy speech face): mouth moves with the voice
                    l.eyeOpen = 1f; l.browY = .12f;
                    l.mouthCurve = .45f; l.mouthOpen = .12f; break;
                case 102: default: // neutral: calm, faint smile
                    l.mouthCurve = .32f; break;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas); canvas.drawColor(Color.BLACK);
            float width = getWidth(), height = getHeight();
            if (width <= 0 || height <= 0) return;
            long now = SystemClock.uptimeMillis();
            boolean music = "music".equals(mode), speech = "speech".equals(mode);
            boolean listening = "listening".equals(mode), thinking = "thinking".equals(mode);
            float seconds = Math.max(0L, now - startedAt) / 1000f;
            boolean still = !animated();

            // Morph the same sketch toward the new expression (no translation).
            // A frame drawn while the view cannot animate (paused, hidden, or a still mode)
            // is the only frame anyone will see, so it must be the finished expression.
            // Leaving it at m=0 painted the empty sketch and the panel looked black.
            float m = (!active || !visible) ? 1f
                    : Math.min(1f, (now - morphAt) / (float)MORPH_MS);
            m = m * m * (3f - 2f * m);
            // Safety net: a morph must finish. If the frame timer never got posted (a
            // layout draw before attach, a paused window) the panel would keep showing
            // this half-blended frame and read as a black screen until the next command.
            if (m < 1f) postInvalidateDelayed(40L);
            shown.blend(from, target, m);
            painted = true;

            // Blink on a natural cadence; it is the single strongest "it is alive" cue.
            if (!still && now >= nextBlink && now >= blinkUntil) {
                blinkUntil = now + 120L;
                nextBlink = now + 2400L + (long)(Math.random() * 2600L);
            }
            boolean blinking = now < blinkUntil;
            float eyeOpen = blinking ? .06f : shown.eyeOpen;

            // Breathing/bobbing is vertical only; lateral motion reads as a sliding page.
            float bob = 0f;
            if (!still) {
                bob = (float)Math.sin(seconds * (music ? 2.6f : 1.4f)) * height * (music ? .012f : .006f);
                if (speech) bob = (float)Math.sin(seconds * 9f) * height * .004f;
            }

            float cx = width / 2f;
            float eyeY = height * .44f + bob;
            float eyeDX = width * .185f;
            float eyeW = width * .105f;
            float eyeH = height * .095f;

            paint.setColor(shown.color);
            paint.setStrokeWidth(Math.max(6f, height / 34f));
            paint.setStrokeCap(Paint.Cap.ROUND);

            boolean musicLive = host != null && host.audioLevel >= 0
                    && SystemClock.uptimeMillis() - host.levelAt < 600L;
            float amp = musicLive ? Math.min(1f, host.audioLevel / 220f) : 0f;
            float beat = musicLive ? amp * 2f - 1f : (float)Math.sin(seconds * (speech ? 12f : 4f));

            for (int side = 0; side < 2; side++) {
                float ex = cx + (side == 0 ? -eyeDX : eyeDX);
                boolean winking = value == 137 && side == 1;
                drawEye(canvas, ex, eyeY, eyeW, eyeH, winking ? .04f : eyeOpen,
                        shown.eyeRound, shown.pupilX, shown.pupilY, shown.look);
                drawBrow(canvas, ex, eyeY - eyeH * 1.75f, eyeW,
                        side == 0 ? shown.browL : shown.browR, shown.browY);
            }

            if (shown.blush > .05f) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor((shown.color & 0x00FFFFFF) | ((int)(90 * shown.blush) << 24));
                for (int side = 0; side < 2; side++) {
                    float bx = cx + (side == 0 ? -eyeDX : eyeDX);
                    bounds.set(bx - eyeW * .75f, eyeY + eyeH * 1.35f,
                            bx + eyeW * .75f, eyeY + eyeH * 1.95f);
                    canvas.drawOval(bounds, paint);
                }
                paint.setColor(shown.color);
            }

            if (shown.tear > .05f) {
                paint.setStyle(Paint.Style.FILL);
                for (int side = 0; side < 2; side++) {
                    float tx = cx + (side == 0 ? -eyeDX : eyeDX) + eyeW * .55f;
                    float ty = eyeY + eyeH * 1.5f + height * .02f * (float)Math.sin(seconds * 3f + side);
                    path.reset();
                    path.moveTo(tx, ty - eyeH * .45f);
                    path.quadTo(tx + eyeH * .3f, ty, tx, ty + eyeH * .45f);
                    path.quadTo(tx - eyeH * .3f, ty, tx, ty - eyeH * .45f);
                    paint.setAlpha((int)(255 * (shown.tear * (side == 0 ? 1f : .7f))));
                    canvas.drawPath(path, paint);
                }
                paint.setAlpha(255);
            }

            float mouthOpen = speech
                    ? Math.max(shown.mouthOpen, .12f + .12f * (beat + 1f) / 2f)
                    : shown.mouthOpen;
            drawMouth(canvas, cx, height * .70f + bob, width * .16f * shown.mouthWidth,
                    height * .13f, shown.mouthCurve, mouthOpen);

            if (shown.mark > .05f) drawAccent(canvas, width, height, shown);

            if (music) {
                // Decorative bars: no FFT, microphone or speaker samples.
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 7; i++) {
                    float level = musicLive
                            ? Math.max(0f, Math.min(1f, amp + .12f * (float)Math.sin(seconds * 6f + i * .8f)))
                            : (1f + (float)Math.sin(seconds * 5f + i * .8f)) / 2f;
                    float barHeight = height * (.025f + .06f * level);
                    float x = width * (.41f + i * .027f);
                    bounds.set(x, height * .95f - barHeight, x + width * .014f, height * .95f);
                    canvas.drawRoundRect(bounds, width * .006f, width * .006f, paint);
                }
            } else if ("paused".equals(mode)) {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRect(width * .47f, height * .86f, width * .49f, height * .94f, paint);
                canvas.drawRect(width * .51f, height * .86f, width * .53f, height * .94f, paint);
            }
            if (listening || thinking) {
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 3; i++) {
                    float radius = height * (.012f + .010f * (1f + (float)Math.sin(seconds * (listening ? 5f : 3f) - i)) / 2f);
                    canvas.drawCircle(width * (.46f + i * .04f), height * .89f, radius, paint);
                }
            }
            if (!drawn) {
                // Rendering never emits another IPC or touches audio/motion.
                drawn = true;
                Log.i("XiaobaiHardware", "DISPLAY_DRAWN face=" + value + " scene_mode=" + mode + " motion=inhibited");
            }
        }

        private void drawEye(Canvas canvas, float ex, float ey, float ew, float eh,
                             float open, float round, float gazeX, float gazeY, int look) {
            if (look == 4) { // heart eyes
                paint.setStyle(Paint.Style.FILL);
                float r = eh * .75f;
                for (int lobe = 0; lobe < 2; lobe++) {
                    canvas.drawCircle(ex + (lobe == 0 ? -r * .5f : r * .5f), ey - r * .25f, r * .62f, paint);
                }
                path.reset();
                path.moveTo(ex - r * 1.05f, ey + r * .1f);
                path.quadTo(ex, ey + r * 1.5f, ex + r * 1.05f, ey + r * .1f);
                path.close();
                canvas.drawPath(path, paint);
                return;
            }
            if (open <= .12f) { // closed: a soft downward line
                paint.setStyle(Paint.Style.STROKE);
                bounds.set(ex - ew, ey - eh * .35f, ex + ew, ey + eh * .45f);
                canvas.drawArc(bounds, 20, 140, false, paint);
                return;
            }
            float h = eh * open;
            bounds.set(ex - ew, ey - h, ex + ew, ey + h);
            if (round < .35f) {
                // Happy arcs: open upward like ^ ^
                paint.setStyle(Paint.Style.STROKE);
                bounds.set(ex - ew, ey - h * .9f, ex + ew, ey + h * 1.1f);
                canvas.drawArc(bounds, 200, 140, false, paint);
                return;
            }
            if (round < .8f) {
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawOval(bounds, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawOval(bounds, paint);
            }
            // Pupil, clamped inside the eye so the gaze never spills out.
            float px = ex + Math.max(-.45f, Math.min(.45f, gazeX)) * ew;
            float py = ey + Math.max(-.45f, Math.min(.45f, gazeY)) * h;
            paint.setColor(Color.BLACK);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(px, py, eh * .42f, paint);
            paint.setColor(shown.color);
        }

        private void drawBrow(Canvas canvas, float ex, float by, float ew, float tilt, float lift) {
            if (Math.abs(tilt) < .08f && Math.abs(lift) < .08f && shown.look != 1) {
                // Neutral brows are omitted so the resting face stays clean.
                if (Math.abs(tilt) < .03f && Math.abs(lift) < .03f) return;
            }
            paint.setStyle(Paint.Style.STROKE);
            float y0 = by - lift * ew * .5f - tilt * ew * .35f;
            float y1 = by - lift * ew * .5f + tilt * ew * .35f;
            canvas.drawLine(ex - ew * .95f, y1, ex + ew * .95f, y0, paint);
        }

        private void drawMouth(Canvas canvas, float cx, float cy, float halfWidth, float maxH,
                               float curve, float open) {
            paint.setStyle(Paint.Style.STROKE);
            if (open > .08f) {
                paint.setStyle(Paint.Style.FILL);
                float h = maxH * (open * .55f);
                bounds.set(cx - halfWidth * (.55f + .45f * open), cy - h, cx + halfWidth * (.55f + .45f * open), cy + h);
                canvas.drawOval(bounds, paint);
                return;
            }
            path.reset();
            float dip = maxH * .8f * curve;
            path.moveTo(cx - halfWidth, cy - dip * .25f);
            path.quadTo(cx, cy + dip, cx + halfWidth, cy - dip * .25f);
            canvas.drawPath(path, paint);
        }

        private void drawAccent(Canvas canvas, float width, float height, Look l) {
            float a = Math.min(1f, l.mark);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor((l.color & 0x00FFFFFF) | ((int)(255 * a) << 24));
            if (l.look == 1) { // anger cross, top right
                float x = width * .76f, y = height * .24f, s = height * .035f;
                canvas.drawLine(x - s, y, x + s, y, paint);
                canvas.drawLine(x, y - s, x, y + s, paint);
                canvas.drawLine(x - s * .7f, y - s * .7f, x - s * .2f, y - s * .2f, paint);
            } else if (l.look == 3) { // question mark, top right
                paint.setStyle(Paint.Style.STROKE);
                float x = width * .78f, y = height * .22f, r = height * .045f;
                bounds.set(x - r, y - r, x + r, y + r);
                canvas.drawArc(bounds, 200, 200, false, paint);
                canvas.drawLine(x, y + r * .9f, x, y + r * 1.5f, paint);
                canvas.drawCircle(x, y + r * 2.1f, r * .18f, paint);
            } else if (l.look == 8) { // rain streaks
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(height * .012f);
                for (int i = 0; i < 5; i++) {
                    float x = width * (.22f + i * .14f), y = height * (.16f + (i % 2) * .05f);
                    canvas.drawLine(x, y, x - height * .018f, y + height * .075f, paint);
                }
                paint.setStrokeWidth(Math.max(6f, height / 34f));
            } else if (l.look == 6) { // sleeping Z Z
                paint.setStyle(Paint.Style.STROKE);
                float x = width * .74f, y = height * .28f, s = height * .028f;
                for (int i = 0; i < 2; i++) {
                    float ox = x + i * s * 1.8f, oy = y - i * s * 1.5f, k = s * (1f + i * .35f);
                    path.reset();
                    path.moveTo(ox - k, oy - k); path.lineTo(ox + k, oy - k);
                    path.lineTo(ox - k, oy + k); path.lineTo(ox + k, oy + k);
                    canvas.drawPath(path, paint);
                }
            } else if (l.look == 7) { // sparkles
                paint.setStyle(Paint.Style.STROKE);
                float ox = width * .77f, oy = height * .25f, s = height * .045f;
                for (int i = 0; i < 4; i++) {
                    double ang = i * Math.PI / 2;
                    canvas.drawLine(ox + (float)Math.cos(ang) * s * .45f, oy + (float)Math.sin(ang) * s * .45f,
                            ox + (float)Math.cos(ang) * s * 1.4f, oy + (float)Math.sin(ang) * s * 1.4f, paint);
                }
            } else if (l.look == 5) { // speechless dots
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 3; i++)
                    canvas.drawCircle(width * (.70f + i * .045f), height * .30f, height * .012f, paint);
            }
            paint.setColor(shown.color);
            paint.setAlpha(255);
        }
    }
}
