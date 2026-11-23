package ru.medprotocol.probe;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Strict bounded PCM WAV input. No silent resampling or channel conversion in this probe. */
public final class WaveAudio {
    public static final int MAX_SAMPLES = 120 * 16000;

    private static int u16(RandomAccessFile f) throws IOException {
        return f.readUnsignedByte() | (f.readUnsignedByte() << 8);
    }
    private static long u32(RandomAccessFile f) throws IOException {
        return (long) u16(f) | ((long) u16(f) << 16);
    }
    private static String tag(RandomAccessFile f) throws IOException {
        byte[] b = new byte[4]; f.readFully(b); return new String(b, StandardCharsets.US_ASCII);
    }

    public static float[] read(File file) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
            if (!tag(f).equals("RIFF")) throw new IOException("Нужен WAV PCM16, моно, 16000 Гц.");
            long limit = u32(f) + 8;
            if (limit > f.length() || !tag(f).equals("WAVE")) throw new IOException("Повреждён WAV.");
            boolean formatOk = false;
            long dataStart = -1, dataSize = -1;
            while (f.getFilePointer() + 8 <= limit) {
                String id = tag(f); long size = u32(f), begin = f.getFilePointer();
                if (size > limit - begin) throw new IOException("Обрезанный WAV.");
                if (id.equals("fmt ")) {
                    if (size < 16) throw new IOException("Повреждён fmt.");
                    int pcm = u16(f), channels = u16(f); long rate = u32(f); u32(f);
                    int align = u16(f), bits = u16(f);
                    if (pcm != 1 || channels != 1 || rate != 16000 || bits != 16 || align != 2)
                        throw new IOException("Нужен WAV PCM16, моно, 16000 Гц. Можно записать в приложении.");
                    formatOk = true;
                } else if (id.equals("data")) { dataStart = begin; dataSize = size; }
                f.seek(begin + size + (size & 1));
            }
            if (!formatOk || dataStart < 0 || dataSize < 640 || dataSize % 2 != 0)
                throw new IOException("В WAV нет корректного аудио (минимум 20 мс).");
            if (dataSize / 2 > MAX_SAMPLES) throw new IOException("Для проверки используйте запись до 120 секунд.");
            float[] samples = new float[(int) dataSize / 2];
            f.seek(dataStart);
            byte[] pcm = new byte[(int) dataSize]; f.readFully(pcm);
            for (int i = 0; i < samples.length; i++)
                samples[i] = (short) ((pcm[2 * i] & 255) | ((pcm[2 * i + 1] & 255) << 8)) / 32768f;
            return samples;
        }
    }

    private static void le(DataOutputStream out, int value, int bytes) throws IOException {
        for (int i = 0; i < bytes; i++) out.write(value >>> (8 * i));
    }
    public static void write(File file, short[] pcm, int length) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file)))) {
            out.writeBytes("RIFF"); le(out, 36 + length * 2, 4); out.writeBytes("WAVEfmt ");
            le(out, 16, 4); le(out, 1, 2); le(out, 1, 2); le(out, 16000, 4);
            le(out, 32000, 4); le(out, 2, 2); le(out, 16, 2);
            out.writeBytes("data"); le(out, length * 2, 4);
            for (int i = 0; i < length; i++) le(out, pcm[i], 2);
        }
    }
}
