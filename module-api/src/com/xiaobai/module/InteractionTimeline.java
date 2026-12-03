package com.xiaobai.module;

/** Correlates actual audio events with display cues, never vendor motor IPC. */
public final class InteractionTimeline {
    public static final class Scene {
        public final long generation;
        public final int face;
        public final boolean motorEnabled;
        public final String motionCue;
        private Scene(long generation, int face) { this(generation, face, "hold"); }
        private Scene(long generation, int face, String cue) {
            this.generation = generation; this.face = face;
            this.motorEnabled = "turn_left".equals(cue) || "turn_right".equals(cue);
            this.motionCue = motorEnabled ? cue : "hold";
        }
    }
    private long generation;
    private int selected = 102;
    private boolean speech;
    private boolean terminal;
    private boolean started;
    private String pendingMotion = "hold";

    public synchronized void select(long token, int face, boolean isSpeech) {
        if (token <= generation || !LocalProtocol.face(face))
            throw new IllegalArgumentException("Invalid scene generation or expression");
        generation = token; selected = face; speech = isSpeech; terminal = false; started = false;
        pendingMotion = "hold";
    }
    public synchronized void interactiveMotion(long token, String cue) {
        if (token != generation || terminal || !"hold".equals(pendingMotion)) return;
        if ("turn_left".equals(cue) || "turn_right".equals(cue)) pendingMotion = cue;
    }
    public synchronized void cancel(long token) {
        if (token <= generation) throw new IllegalArgumentException("Cancellation generation must advance");
        generation = token; selected = 102; speech = false; terminal = false; started = false;
        pendingMotion = "hold";
    }
    public synchronized Scene onEvent(long token, int event) {
        if (token != generation || terminal) return null;
        switch (event) {
            case LocalProtocol.ACCEPTED: return null;
            case LocalProtocol.STARTED:
                if (started) return null;
                started = true; return new Scene(token, speech ? 1003 : selected, pendingMotion);
            case LocalProtocol.PAUSED:
                return started ? new Scene(token, selected) : null;
            case LocalProtocol.RESUMED:
                return started ? new Scene(token, speech ? 1003 : selected) : null;
            case LocalProtocol.COMPLETED:
                if (!started) return null;
                terminal = true; return new Scene(token, selected);
            case LocalProtocol.STOPPED:
                terminal = true; return new Scene(token, 102);
            case LocalProtocol.FAILED: case LocalProtocol.REJECTED:
                terminal = true; return new Scene(token, 120);
            default: return null;
        }
    }
}
