package com.xiaobai.core;

import android.media.AudioRecord;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Runs the real private session with deterministic Android boundary doubles. */
public final class MicCaptureStatsHarness implements MicCapture.EpochListener {
    static final List<Step> steps = new ArrayList<Step>();
    static final StringBuilder trace = new StringBuilder();
    static MicCapture capture;
    static int cursor, segments;
    static long epoch;
    static boolean suppress, media;
    static final class Step {
        final int count, amplitude; final boolean gate, playing, cancel;
        Step(int n, int a, boolean g, boolean m, boolean c) {
            count=n; amplitude=a; gate=g; playing=m; cancel=c;
        }
    }
    static void add(int times, int n, int amplitude, boolean gate, boolean playing, boolean cancel) {
        for (int i=0;i<times;i++) steps.add(new Step(n, amplitude, gate, playing, cancel));
    }
    public static int read(short[] frame, int offset, int length) {
        check(offset == 0 && length == 512, "read contract");
        if (cursor == steps.size()) { capture.stop(); return -1; }
        Step s = steps.get(cursor++);
        SystemClock.now += 2000;
        suppress=s.gate; media=s.playing;
        if (s.cancel) epoch++;
        for (int i=0;i<s.count;i++) frame[i]=(short)(100+(i%2==0 ? s.amplitude : -s.amplitude));
        trace.append("read:").append(s.count).append(';');
        return s.count;
    }
    public boolean suppressMic() { trace.append("suppress:").append(suppress).append(';'); return suppress; }
    public boolean mediaPlaying() { trace.append("media:").append(media).append(';'); return media; }
    public long captureEpoch() { trace.append("epoch:").append(epoch).append(';'); return epoch; }
    public void segment(short[] pcm) { recordSegment(pcm, -1, -1); }
    public void segment(short[] pcm, long e, long at) { recordSegment(pcm, e, at); }
    static void recordSegment(short[] pcm, long e, long at) {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            for (short value:pcm) { digest.update((byte)value); digest.update((byte)(value>>8)); }
            trace.append("segment:").append(pcm.length).append(':').append(e).append(':').append(at).append(':');
            for (byte value:digest.digest()) trace.append(String.format("%02x", value & 255));
            trace.append(';'); segments++;
        } catch (Exception error) { throw new AssertionError(error); }
    }
    public void duck(boolean value) { duck(value, -1); }
    public void duck(boolean value, long e) { trace.append("duck:").append(value).append(':').append(e).append(';'); }
    public void micStatus(boolean ready) { trace.append("ready:").append(ready).append(';'); }
    public static void event(String message) { trace.append(message).append(';'); }
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static double value(String line, String key) {
        for (String part:line.split(" ")) if (part.startsWith(key+"=")) return Double.parseDouble(part.substring(key.length()+1));
        throw new AssertionError(key+" missing: "+line);
    }
    static void runSession() throws Exception {
        Field running=MicCapture.class.getDeclaredField("running"); running.setAccessible(true); running.setBoolean(capture,true);
        Field generation=MicCapture.class.getDeclaredField("generation"); generation.setAccessible(true);
        Method session=MicCapture.class.getDeclaredMethod("session",long.class); session.setAccessible(true);
        session.invoke(capture,generation.getLong(capture));
        check(AudioRecord.live==0, "recorder leaked");
    }
    static void verifyStats(boolean legacy) throws Exception {
        Field field=MicCapture.class.getDeclaredField("frameStats"); field.setAccessible(true);
        Object stats=field.get(capture);
        Method snapshot=stats.getClass().getDeclaredMethod("snapshot",long.class); snapshot.setAccessible(true);
        List<String> windows=new ArrayList<String>();
        for (String line:Log.lines) if (line.startsWith("MIC_DIAG ")) windows.add(line);
        windows.add((String)snapshot.invoke(stats,0L));
        long expectedSamples=0, errors=0, suppressed=0, drops=0, frames=0;
        double expectedSum=0, expectedSquares=0, expectedAc=0;
        for (Step s:steps) {
            if (s.count>0) { expectedSamples+=s.count; frames++; }
            else errors++;
            if (s.cancel && !legacy) drops++;
            else if (s.count>0 && s.gate) suppressed++;
            double sum=0, squares=0;
            for (int i=0;i<s.count;i++) {
                double sample=100+(i%2==0 ? s.amplitude : -s.amplitude);
                sum+=sample; squares+=sample*sample;
            }
            expectedSum+=sum; expectedSquares+=squares;
            if (s.count>0) expectedAc+=squares-sum*sum/s.count;
        }
        long reads=0, samples=0, actualFrames=0, actualErrors=0, actualSuppressed=0, actualDrops=0;
        double actualSum=0, actualSquares=0, actualAc=0;
        for (String line:windows) {
            reads+=(long)value(line,"reads"); samples+=(long)value(line,"samples");
            actualFrames+=(long)value(line,"frames"); actualErrors+=(long)value(line,"read_errors");
            actualSuppressed+=(long)value(line,"suppressed_frames"); actualDrops+=(long)value(line,"epoch_drop_reads");
            check(value(line,"raw_peak")<=32768 && value(line,"rail_ratio")<=1, "amplitude range");
            double n=value(line,"samples"), raw=value(line,"raw_rms"), ac=value(line,"ac_rms");
            actualSum+=value(line,"dc")*n; actualSquares+=raw*raw*n; actualAc+=ac*ac*n;
        }
        check(reads==steps.size() && samples==expectedSamples && actualFrames==frames, "read/sample denominator");
        check(actualErrors==errors && actualSuppressed==suppressed && actualDrops==drops, "gate/error counters");
        check(Math.abs(actualSum-expectedSum)<.01, "raw DC before epoch clearing");
        check(Math.abs(actualSquares-expectedSquares)<1, "raw energy/prefix");
        check(Math.abs(actualAc-expectedAc)<1, "AC energy/prefix");
        check(windows.size()>=4, "diagnostics never emitted");
        long last=0;
        for (int i=0;i<Log.lines.size();i++) {
            if (!Log.lines.get(i).startsWith("MIC_DIAG ")) continue;
            long time=Log.times.get(i); check(time-last>=60000, "limiter reset/burst"); last=time;
        }
    }
    public static void main(String[] args) throws Exception {
        boolean legacy=args[0].equals("legacy");
        Log.throwOnWrite=args[0].equals("throw-log");
        MicCaptureStatsHarness listener=new MicCaptureStatsHarness();
        MicCapture.Listener adapter=legacy ? new MicCapture.Listener() {
            public boolean suppressMic(){return listener.suppressMic();}
            public boolean mediaPlaying(){return listener.mediaPlaying();}
            public void segment(short[] s){listener.segment(s);}
            public void duck(boolean value){listener.duck(value);}
            public void micStatus(boolean ready){listener.micStatus(ready);}
        } : listener;
        capture=new MicCapture(adapter);
        add(5,512,0,false,false,false); add(6,512,6000,false,false,false); add(20,512,0,false,false,false);
        add(2,512,30000,true,false,false); // Suppressed raw samples still measured.
        add(1,512,30000,true,false,true); // Epoch takes precedence over suppression.
        add(1,-3,0,false,false,true); // Error and epoch overlap, original retry policy wins.
        add(1,3,100,false,false,false); // Short read with stale frame suffix.
        add(5,512,0,false,true,false); add(6,512,6000,false,true,false); add(20,512,0,false,true,false);
        add(1,0,0,false,false,false); add(1,-3,0,false,false,false);
        add(1,512,0,false,false,false); // Success resets consecutive read errors.
        add(10,-3,0,false,false,false);
        runSession();
        check(segments==2, "expected two unchanged VAD segments");
        check(trace.indexOf("ready:false")>=0, "ten-error retry missing");
        // Same capture across recorder sessions; diagnostics limiter must survive.
        add(50,512,0,false,false,false); runSession();
        check(AudioRecord.created==2 && AudioRecord.live==0, "session lifecycle");
        if (args[1].equals("candidate")) verifyStats(legacy);
        System.out.println(trace.toString());
    }
}
