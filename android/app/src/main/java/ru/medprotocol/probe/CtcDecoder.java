package ru.medprotocol.probe;

import java.util.Map;

/** Greedy CTC and whitespace cleanup from onnx-asr 0.12.0. */
public final class CtcDecoder {

    public static String decode(float[][] scores, int validFrames, Map<Integer, String> vocab, int blank) {
        if (validFrames < 0 || validFrames > scores.length) throw new IllegalArgumentException("CTC frame count");
        StringBuilder out = new StringBuilder();
        int previous = blank;
        for (int t = 0; t < validFrames; t++) {
            if (scores[t].length == 0) throw new IllegalArgumentException("Empty CTC row");
            int best = 0;
            for (int i = 1; i < scores[t].length; i++) if (scores[t][i] > scores[t][best]) best = i;
            if (best != blank && best != previous) {
                String token = vocab.get(best);
                if (token == null) throw new IllegalArgumentException("Unknown CTC token " + best);
                out.append(token.replace('\u2581', ' '));
            }
            previous = best;
        }
        // This pinned character vocabulary contains Russian letters and the space marker only.
        // Collapse its spaces directly: Android does not support Java's UNICODE_CHARACTER_CLASS flag.
        return out.toString().replaceAll(" +", " ").trim();
    }

    /** Exact full-coverage chunk boundaries of audio_mvp.audio.audio_chunks. */
    public static int chunkEnd(float[] samples, int start) {
        int end = Math.min(start + 20 * 16000, samples.length);
        if (end < samples.length) {
            end = Math.min(end, samples.length - 6 * 16000);
            int best = -1;
            double energy = Double.POSITIVE_INFINITY;
            for (int p = start + 12 * 16000; p <= end - 3200; p += 1600) {
                double sum = 0;
                for (int j = p; j < p + 3200; j++) sum += (double) samples[j] * samples[j];
                if (sum < energy) { energy = sum; best = p; }
            }
            if (best < 0) throw new IllegalArgumentException("Chunk boundary");
            end = best + 1600;
        }
        return end;
    }
}
