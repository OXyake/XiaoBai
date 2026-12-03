package com.xiaobai.player;

import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

public class EarManager implements Runnable {
    public static final String TAG = "XiaobaiEar";
    private static final int SAMPLE_RATE = 16000;
    private static final String SERVER_URL = "http://192.168.124.200:8765/api/voice_in";

    private final PlayerService service;
    private volatile boolean running = false;
    private Thread workerThread;
    private volatile AudioRecord activeRecorder;
    private final AtomicBoolean uploadPending = new AtomicBoolean(false);
    private static volatile boolean isPlaying = false;

    public EarManager(PlayerService service) {
        this.service = service;
    }

    public static void setPlaying(boolean playing) {
        isPlaying = playing;
        Log.i(TAG, "Playback state changed: isPlaying=" + playing);
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        workerThread = new Thread(this, "XiaobaiEarWorker");
        workerThread.start();
        Log.i(TAG, "EarManager started");
    }

    public synchronized void stop() {
        running = false;
        AudioRecord current = activeRecorder;
        if (current != null) {
            try { current.stop(); } catch (Exception ignored) {}
        }
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        Log.i(TAG, "EarManager stopped");
    }

    @Override
    public void run() {
        while (running) {
            recordSession();
            if (!running) break;
            try { Thread.sleep(250); } catch (InterruptedException e) { break; }
            Log.w(TAG, "Reopening microphone after recorder failure");
        }
    }

    private void recordSession() {
        int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord recorder = null;
        try {
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf * 4, 4096));
            activeRecorder = recorder;

            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord init failed!");
                return;
            }

            recorder.startRecording();
            Log.i(TAG, "Microphone listening started...");

            short[] buffer = new short[512]; // 32ms frame
            ByteArrayOutputStream speechBuffer = new ByteArrayOutputStream();
            byte[][] preRoll = new byte[4][1024];
            int preRollIdx = 0;

            int silenceFrames = 0;
            boolean speaking = false;
            double noiseFloor = 600.0;
            double peakRms = 0.0;
            int readErrors = 0;
            int warmupFrames = 5;

            while (running) {
                // Keep draining the hardware ring even when excluding TTS.
                int read = recorder.read(buffer, 0, buffer.length);
                if (read <= 0) {
                    if (!running || ++readErrors >= 10) throw new java.io.IOException("AudioRecord read failed: " + read);
                    try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                    continue;
                }
                readErrors = 0;

                if (warmupFrames > 0) {
                    warmupFrames--;
                    continue;
                }

                if (PlayerService.shouldSuppressMic() || uploadPending.get()) {
                    speaking = false;
                    speechBuffer.reset();
                    silenceFrames = 0;
                    peakRms = 0.0;
                    for (int k = 0; k < preRoll.length; k++) preRoll[k] = null;
                    preRollIdx = 0;
                    continue;
                }

                // 滤除硬件直流偏置 (DC Offset)，彻底解决虚假底噪导致 3 米外远场失灵的问题！
                long sumRaw = 0;
                for (int i = 0; i < read; i++) {
                    sumRaw += buffer[i];
                }
                short dcOffset = (short)(sumRaw / read);

                long sumDiff = 0;
                byte[] currentFrameBytes = new byte[read * 2];
                for (int i = 0; i < read; i++) {
                    short cleanSample = (short)Math.max(-32768, Math.min(32767, (int)buffer[i] - dcOffset));
                    sumDiff += (long) cleanSample * cleanSample;
                    currentFrameBytes[i * 2] = (byte)(cleanSample & 0xff);
                    currentFrameBytes[i * 2 + 1] = (byte)((cleanSample >> 8) & 0xff);
                }
                double rms = Math.sqrt((double) sumDiff / read);

                if (!speaking) {
                    noiseFloor = Math.min(1000.0, Math.max(350.0, noiseFloor * 0.95 + rms * 0.05));
                }

                // 动态门限计算：静止时灵敏门限，过滤房间远端微弱杂音与电视絮叨
                double triggerThreshold;
                if (isPlaying) {
                    triggerThreshold = Math.max(noiseFloor * 1.5, 2600.0);
                } else {
                    triggerThreshold = Math.max(noiseFloor * 1.7, 1400.0);
                }

                if (!speaking) {
                    if (rms > triggerThreshold) {
                        Log.i(TAG, "Speech triggered! trueRms=" + (int)rms + " thr=" + (int)triggerThreshold + " isPlaying=" + isPlaying);
                        speaking = true;
                        silenceFrames = 0;
                        peakRms = rms;
                        speechBuffer.reset();
                        // 播放音乐中一旦触发人声呼唤，瞬间压低音乐音量（Ducking），让语音清晰采集！
                        if (isPlaying) {
                            PlayerService.duckVolume(true);
                        }
                        for (int k = 0; k < 4; k++) {
                            int idx = (preRollIdx + k) % 4;
                            if (preRoll[idx] != null && preRoll[idx].length > 0) {
                                speechBuffer.write(preRoll[idx], 0, preRoll[idx].length);
                            }
                        }
                        speechBuffer.write(currentFrameBytes, 0, currentFrameBytes.length);
                    } else {
                        // Only prior frames belong in the pre-roll ring.
                        preRoll[preRollIdx % 4] = currentFrameBytes;
                        preRollIdx++;
                    }
                } else {
                    speechBuffer.write(currentFrameBytes, 0, currentFrameBytes.length);
                    if (rms > peakRms) peakRms = rms;

                    double stopThreshold;
                    if (isPlaying) {
                        stopThreshold = Math.max(noiseFloor * 1.2, 1800.0);
                    } else {
                        stopThreshold = Math.max(noiseFloor * 1.35, 1000.0);
                    }

                    if (rms < stopThreshold) {
                        silenceFrames++;
                    } else {
                        silenceFrames = 0;
                    }

                    int dynamicMaxSilence = (speechBuffer.size() <= SAMPLE_RATE * 2 * 1.5) ? 10 : 20;
                    int maxSilence = isPlaying ? 10 : dynamicMaxSilence;
                    int maxBytes = isPlaying ? (int)(SAMPLE_RATE * 2 * 2.0) : (int)(SAMPLE_RATE * 2 * 4.2);

                    if (silenceFrames >= maxSilence || speechBuffer.size() > maxBytes) {
                        Log.i(TAG, "Sentence completed in " + (speechBuffer.size() / 32000.0) + "s! Uploading immediately.");
                        speaking = false;
                        silenceFrames = 0;
                        double completedPeakRms = peakRms;
                        peakRms = 0.0;

                        byte[] pcmData = speechBuffer.toByteArray();
                        speechBuffer.reset();

                        if (pcmData.length >= 16000 && completedPeakRms > 700.0) { // >= 0.5s 且真实发音
                            uploadAsync(pcmData);
                        } else {
                            if (isPlaying) {
                                PlayerService.duckVolume(false);
                            }
                            Log.i(TAG, "Utterance noise/too short, discarded.");
                        }
                    }
                }
            }
        } catch (Exception exc) {
            Log.e(TAG, "EarManager error: " + exc.getMessage());
        } finally {
            activeRecorder = null;
            if (recorder != null) {
                try { recorder.stop(); } catch (Exception ignored) {}
                try { recorder.release(); } catch (Exception ignored) {}
            }
        }
    }

    private void uploadAsync(byte[] pcmData) {
        if (!uploadPending.compareAndSet(false, true)) return;
        new Thread(new Uploader(pcmData, this), "AudioUploader").start();
    }

    private static class Uploader implements Runnable {
        private final byte[] pcmData;
        private final EarManager owner;
        private final PlayerService service;
        private final long generation;

        public Uploader(byte[] pcmData, EarManager owner) {
            this.pcmData = pcmData;
            this.owner = owner;
            this.service = owner.service;
            this.generation = PlayerService.interactionGeneration();
        }

        private static JSONObject validBrainEnvelope(String text) throws Exception {
            if (text == null || !text.trim().startsWith("{")) throw new java.io.IOException("Invalid brain envelope");
            JSONObject json = new JSONObject(text);
            if (!json.has("ok")) throw new java.io.IOException("Missing brain result");
            return json;
        }

        @Override
        public void run() {
            HttpURLConnection conn = null;
            InputStream in = null;
            boolean handledByServer = false;
            try {
                Log.i(TAG, "Uploading " + pcmData.length + " bytes (" + (pcmData.length / 32000.0) + "s) to " + SERVER_URL);
                URL url = new URL(SERVER_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(800);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Content-Type", "application/octet-stream");
                conn.setRequestProperty("X-Sample-Rate", String.valueOf(SAMPLE_RATE));
                conn.setRequestProperty("X-Edge-Routing", "1");

                DataOutputStream out = new DataOutputStream(conn.getOutputStream());
                out.write(pcmData);
                out.flush();
                out.close();

                int code = conn.getResponseCode();
                Log.i(TAG, "Upload response code: " + code);
                if (code == 200 && service != null) {
                    in = conn.getInputStream();
                    ByteArrayOutputStream respBuf = new ByteArrayOutputStream();
                    byte[] tmp = new byte[1024];
                    int r;
                    while ((r = in.read(tmp)) > 0) {
                        respBuf.write(tmp, 0, r);
                        if (respBuf.size() > 65536) throw new java.io.IOException("Brain response too large");
                    }
                    String respStr = respBuf.toString("UTF-8");
                    JSONObject response = validBrainEnvelope(respStr);
                    Log.i(TAG, "Valid brain response bytes=" + respBuf.size());
                    if (owner.running && service.acceptsInteraction(generation)) {
                        if (response.has("recognized_text")) {
                            StandaloneBrain.getInstance(service).handleText(response.optString("recognized_text", ""), generation);
                        } else {
                            service.applyBrainResponse(respStr, generation);
                        }
                    }
                    handledByServer = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "Host request unavailable: " + e.getClass().getSimpleName());
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Exception ignored) {}
                }
                if (conn != null) conn.disconnect();
                // Includes ignored/noise responses, non-200 and timeouts.
                PlayerService.duckVolume(false);
            }

            try {
                if (!handledByServer && service != null && owner.running && service.acceptsInteraction(generation)) {
                    try {
                        StandaloneBrain.getInstance(service).processAudio(pcmData, generation);
                    } catch (Exception ex) {
                        Log.e(TAG, "StandaloneBrain process failed: " + ex.getClass().getSimpleName());
                    }
                }
            } finally {
                owner.uploadPending.set(false);
                PlayerService.duckVolume(false);
            }
        }
    }
}
