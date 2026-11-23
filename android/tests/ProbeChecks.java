package ru.medprotocol.probe;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Host JVM checks for CTC alignment and complete audio coverage, without Android or models. */
public final class ProbeChecks {
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
    private static float[][] scores(int... ids) {
        float[][] out = new float[ids.length][4];
        for (int t = 0; t < ids.length; t++) out[t][ids[t]] = 1;
        return out;
    }
    public static void main(String[] args) throws Exception {
        Map<Integer, String> vocab = Map.of(0, "<blk>", 1, "а", 2, "б", 3, "▁");
        check(CtcDecoder.decode(scores(3, 1, 1, 0, 1, 2, 0, 2), 8, vocab, 0).equals("аабб"), "CTC repeated tokens and blank");
        check(CtcDecoder.decode(scores(1, 0, 2, 1), 3, vocab, 0).equals("аб"), "Ignore padded output frames");
        check(CtcDecoder.decode(scores(3, 1, 3, 0, 3, 2, 3), 7, vocab, 0).equals("а б"), "Cyrillic word spacing and trim");
        for (int length : new int[] {320, 16000, 320000, 320001, 480000, 1920000}) {
            float[] audio = new float[length]; int start = 0;
            while (start < length) {
                int end = CtcDecoder.chunkEnd(audio, start);
                check(end > start && end <= length && end - start <= 320000, "Full chunk coverage " + length);
                start = end;
            }
            check(start == length, "No discarded tail");
        }
        File wave = Files.createTempFile("gigaam-probe-", ".wav").toFile();
        try {
            short[] pcm = new short[320]; pcm[0] = Short.MIN_VALUE; pcm[1] = Short.MAX_VALUE;
            WaveAudio.write(wave, pcm, pcm.length);
            float[] decoded = WaveAudio.read(wave);
            check(decoded.length == 320 && decoded[0] == -1 && decoded[1] == 32767 / 32768f, "PCM16 scaling");
            try (RandomAccessFile f = new RandomAccessFile(wave, "rw")) { f.seek(24); f.write(0); }
            try { WaveAudio.read(wave); throw new AssertionError("Wrong sample rate accepted"); }
            catch (IOException expected) { }
            WaveAudio.write(wave, pcm, pcm.length);
            try (RandomAccessFile f = new RandomAccessFile(wave, "rw")) { f.setLength(60); }
            try { WaveAudio.read(wave); throw new AssertionError("Truncated WAV accepted"); }
            catch (IOException expected) { }
        } finally { Files.deleteIfExists(wave.toPath()); }
        System.out.println("PASS: CTC, padded frames, chunk coverage, PCM16, WAV validation");
    }
}
