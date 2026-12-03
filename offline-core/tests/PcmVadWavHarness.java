package com.xiaobai.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.util.Arrays;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.AudioFileFormat;

/** Host adapter only: WAV bytes go through the production accept() unchanged. */
public final class PcmVadWavHarness {
    private static short[] read(File file) throws Exception {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(file)) {
            AudioFormat f = in.getFormat();
            if (!AudioFormat.Encoding.PCM_SIGNED.equals(f.getEncoding()) || f.isBigEndian()
                    || f.getSampleRate() != 16000 || f.getChannels() != 1
                    || f.getSampleSizeInBits() != 16 || f.getFrameSize() != 2)
                throw new IllegalArgumentException("Expected PCM16LE mono 16kHz WAV: " + f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
            byte[] bytes = out.toByteArray();
            short[] pcm = new short[bytes.length / 2];
            for (int i = 0; i < pcm.length; i++)
                pcm[i] = (short)((bytes[i * 2] & 255) | (bytes[i * 2 + 1] << 8));
            return pcm;
        }
    }

    private static void write(File file, short[] pcm) throws Exception {
        byte[] bytes = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            bytes[2 * i] = (byte)pcm[i]; bytes[2 * i + 1] = (byte)(pcm[i] >> 8);
        }
        AudioFormat f = new AudioFormat(16000, 16, 1, true, false);
        try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(bytes), f, pcm.length)) {
            AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file);
        }
    }

    // Diagnostic observation only; these values never determine expected results.
    private static int voiced(PcmVad vad) throws Exception {
        Field f = PcmVad.class.getDeclaredField("voiced"); f.setAccessible(true);
        return f.getInt(vad);
    }

    public static void main(String[] args) throws Exception {
        File input = new File(args[0]), output = new File(args[1]);
        boolean media = Boolean.parseBoolean(args[2]);
        String[] sizes = args[3].split(",");
        int[] chunks = new int[sizes.length];
        int largest = 0;
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = Integer.parseInt(sizes[i]);
            if (chunks[i] < 1 || chunks[i] > 4096) throw new IllegalArgumentException("chunk");
            largest = Math.max(largest, chunks[i]);
        }
        int resetAt = args.length > 4 ? Integer.parseInt(args[4]) : -1;
        output.mkdirs();
        short[] pcm = read(input), buffer = new short[largest];
        PcmVad vad = new PcmVad();
        StringBuilder segments = new StringBuilder(), candidates = new StringBuilder();
        int offset = 0, calls = 0, emitted = 0, candidateVoiced = 0, segmentStart = 0;
        while (offset < pcm.length) {
            if (offset == resetAt) { vad.reset(); candidateVoiced = 0; }
            int count = Math.min(chunks[calls++ % chunks.length], pcm.length - offset);
            if (offset < resetAt) count = Math.min(count, resetAt - offset);
            // Poison the unused tail to catch accidental reads past count.
            Arrays.fill(buffer, (short)32767);
            System.arraycopy(pcm, offset, buffer, 0, count);
            short[] original = buffer.clone();
            boolean prior = vad.talking();
            candidateVoiced = Math.max(candidateVoiced, voiced(vad));
            short[] result = vad.accept(buffer, count, media);
            if (!Arrays.equals(buffer, original)) throw new AssertionError("input mutated");
            offset += count;
            if (!prior && vad.talking()) {
                Field used = PcmVad.class.getDeclaredField("used"); used.setAccessible(true);
                segmentStart = offset - used.getInt(vad);
            }
            candidateVoiced = Math.max(candidateVoiced, voiced(vad));
            if (prior && !vad.talking()) {
                if (candidates.length() > 0) candidates.append(',');
                candidates.append("{\"end\":").append(offset)
                    .append(",\"voiced_before_end\":").append(candidateVoiced)
                    .append(",\"emitted\":").append(result != null).append('}');
                candidateVoiced = 0;
            }
            if (result == null) continue;
            if (segments.length() > 0) segments.append(',');
            String filename = "segment-" + emitted++ + ".wav";
            write(new File(output, filename), result);
            segments.append("{\"end\":").append(offset).append(",\"samples\":")
                .append(result.length).append(",\"start\":").append(segmentStart)
                .append(",\"wav\":\"").append(filename).append("\"}");
        }
        System.out.println("{\"input_samples\":" + pcm.length + ",\"calls\":" + calls
            + ",\"talking\":" + vad.talking() + ",\"segments\":[" + segments
            + "],\"candidates\":[" + candidates + "]}");
    }
}
