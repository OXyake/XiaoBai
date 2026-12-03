package com.xiaobai.core;

import java.io.*;
import java.util.*;

/**
 * Host harness for comparing VAD idle spinning and decoding latency under realistic robot acoustic conditions.
 * Realistic robot mic baseline (from deployed MIC_DIAG): DC = -2324, AC RMS = 1289.
 * RTF on ARM32 single thread is approx 1.55 (1550 ms decode per 1000 ms audio).
 */
public final class VadLatencyContrastHarness {
    private static final double ROBOT_DC = -2324.0;
    private static final double ROBOT_AC_RMS = 1289.0;
    private static final double RTF = 1.55;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: VadLatencyContrastHarness <mode> [fixture_path]");
            System.exit(1);
        }
        String mode = args[0];
        PcmVad vad = new PcmVad();
        Random rng = new Random(42);
        short[] frame = new short[512];

        if ("idle_noise".equals(mode)) {
            // 60 seconds of realistic robot microphone background noise
            int totalFrames = (16000 * 60) / 512;
            List<Integer> segSamples = new ArrayList<Integer>();
            long totalAudioSamples = 0;

            for (int i = 0; i < totalFrames; i++) {
                for (int s = 0; s < 512; s++) {
                    double val = ROBOT_DC + rng.nextGaussian() * ROBOT_AC_RMS;
                    frame[s] = (short)Math.max(-32768, Math.min(32767, Math.round(val)));
                }
                short[] res = vad.accept(frame, 512, false);
                if (res != null) {
                    segSamples.add(res.length);
                    totalAudioSamples += res.length;
                }
            }

            double totalAudioSec = totalAudioSamples / 16000.0;
            long estimatedDecodeMs = Math.round(totalAudioSec * RTF * 1000.0);

            StringBuilder sb = new StringBuilder();
            sb.append("{\"mode\":\"idle_noise\",");
            sb.append("\"segment_count\":").append(segSamples.size()).append(",");
            sb.append("\"segments\":").append(segSamples.toString()).append(",");
            sb.append("\"total_audio_samples\":").append(totalAudioSamples).append(",");
            sb.append("\"total_audio_seconds\":").append(String.format(Locale.US, "%.3f", totalAudioSec)).append(",");
            sb.append("\"estimated_decode_ms\":").append(estimatedDecodeMs).append("}");
            System.out.println(sb.toString());

        } else if ("speech_and_noise".equals(mode)) {
            // 2s lead noise, 1s speech (or fixture), 5s tail noise
            List<Integer> segSamples = new ArrayList<Integer>();

            // 2s lead noise
            for (int i = 0; i < (16000 * 2) / 512; i++) {
                for (int s = 0; s < 512; s++) {
                    double val = ROBOT_DC + rng.nextGaussian() * ROBOT_AC_RMS;
                    frame[s] = (short)Math.max(-32768, Math.min(32767, Math.round(val)));
                }
                short[] res = vad.accept(frame, 512, false);
                if (res != null) segSamples.add(res.length);
            }

            // 1s speech (16000 samples @ RMS ~ 6000) mixed with noise
            for (int i = 0; i < 16000 / 512; i++) {
                for (int s = 0; s < 512; s++) {
                    double speech = 6000.0 * Math.sin(2 * Math.PI * 300 * s / 16000);
                    double val = ROBOT_DC + speech + rng.nextGaussian() * ROBOT_AC_RMS;
                    frame[s] = (short)Math.max(-32768, Math.min(32767, Math.round(val)));
                }
                short[] res = vad.accept(frame, 512, false);
                if (res != null) segSamples.add(res.length);
            }

            // 5s tail noise
            for (int i = 0; i < (16000 * 5) / 512; i++) {
                for (int s = 0; s < 512; s++) {
                    double val = ROBOT_DC + rng.nextGaussian() * ROBOT_AC_RMS;
                    frame[s] = (short)Math.max(-32768, Math.min(32767, Math.round(val)));
                }
                short[] res = vad.accept(frame, 512, false);
                if (res != null) segSamples.add(res.length);
            }

            int firstSeg = segSamples.isEmpty() ? 0 : segSamples.get(0);
            double firstSec = firstSeg / 16000.0;
            long estimatedDecodeMs = Math.round(firstSec * RTF * 1000.0);

            StringBuilder sb = new StringBuilder();
            sb.append("{\"mode\":\"speech_and_noise\",");
            sb.append("\"segment_count\":").append(segSamples.size()).append(",");
            sb.append("\"segments\":").append(segSamples.toString()).append(",");
            sb.append("\"first_segment_samples\":").append(firstSeg).append(",");
            sb.append("\"first_segment_seconds\":").append(String.format(Locale.US, "%.3f", firstSec)).append(",");
            sb.append("\"estimated_decode_ms\":").append(estimatedDecodeMs).append("}");
            System.out.println(sb.toString());

        } else if ("timeout_trimming".equals(mode)) {
            // 5 warmup frames
            for (int i = 0; i < 5; i++) vad.accept(frame, 512, false);

            // 1s speech (16000 samples)
            for (int i = 0; i < 16000 / 512; i++) {
                for (int s = 0; s < 512; s++) {
                    double val = ROBOT_DC + 6000.0 * Math.sin(2 * Math.PI * 300 * s / 16000);
                    frame[s] = (short)Math.max(-32768, Math.min(32767, Math.round(val)));
                }
                vad.accept(frame, 512, false);
            }

            // 6s of trailing frames where silence never accumulates to 640ms (forces buffer to 96000)
            // By feeding silence=0 intermittently or filling buffer
            List<Integer> segSamples = new ArrayList<Integer>();
            for (int i = 0; i < (16000 * 6) / 512; i++) {
                for (int s = 0; s < 512; s++) {
                    // low noise
                    frame[s] = (short)Math.max(-32768, Math.min(32767, Math.round(ROBOT_DC)));
                }
                short[] res = vad.accept(frame, 512, false);
                if (res != null) segSamples.add(res.length);
            }

            StringBuilder sb = new StringBuilder();
            sb.append("{\"mode\":\"timeout_trimming\",");
            sb.append("\"segment_count\":").append(segSamples.size()).append(",");
            sb.append("\"segments\":").append(segSamples.toString()).append("}");
            System.out.println(sb.toString());

        } else if ("clicks_and_bursts".equals(mode)) {
            // Warmup
            for (int i = 0; i < 5; i++) vad.accept(frame, 512, false);

            int emitted = 0;
            // 1) Click
            frame[0] = 32767;
            for (int s = 1; s < 512; s++) frame[s] = 0;
            if (vad.accept(frame, 512, false) != null) emitted++;
            for (int i = 0; i < 20; i++) {
                for (int s = 0; s < 512; s++) frame[s] = 0;
                if (vad.accept(frame, 512, false) != null) emitted++;
            }

            // 2) 32ms tone (512 samples)
            for (int s = 0; s < 512; s++) frame[s] = (short)(6000 * Math.sin(2 * Math.PI * 250 * s / 16000));
            if (vad.accept(frame, 512, false) != null) emitted++;
            for (int i = 0; i < 20; i++) {
                for (int s = 0; s < 512; s++) frame[s] = 0;
                if (vad.accept(frame, 512, false) != null) emitted++;
            }

            // 3) 128ms tone (2048 samples = 4 frames)
            for (int f = 0; f < 4; f++) {
                for (int s = 0; s < 512; s++) frame[s] = (short)(6000 * Math.sin(2 * Math.PI * 250 * s / 16000));
                if (vad.accept(frame, 512, false) != null) emitted++;
            }
            for (int i = 0; i < 20; i++) {
                for (int s = 0; s < 512; s++) frame[s] = 0;
                if (vad.accept(frame, 512, false) != null) emitted++;
            }

            StringBuilder sb = new StringBuilder();
            sb.append("{\"mode\":\"clicks_and_bursts\",");
            sb.append("\"emitted_count\":").append(emitted).append("}");
            System.out.println(sb.toString());

        } else {
            System.err.println("Unknown mode: " + mode);
            System.exit(1);
        }
    }
}
