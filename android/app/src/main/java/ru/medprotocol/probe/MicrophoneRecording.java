package ru.medprotocol.probe;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.File;
import java.io.IOException;
import java.util.function.IntConsumer;

final class MicrophoneRecording implements ChecklistAudio.Recording {
    private static final int RATE = 16000;

    private final AudioRecord microphone;
    private volatile boolean stopping;

    private MicrophoneRecording(AudioRecord microphone) { this.microphone = microphone; }

    static MicrophoneRecording start(Context context) throws IOException {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Microphone permission denied");
        }
        int buffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (buffer <= 0) throw new IOException("Микрофон не поддерживает 16 кГц.");
        AudioRecord microphone = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(buffer, 8192));
        try {
            if (microphone.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IOException("Не удалось открыть микрофон.");
            }
            microphone.startRecording();
            if (microphone.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Не удалось начать запись.");
            }
            return new MicrophoneRecording(microphone);
        } catch (IOException | RuntimeException error) {
            microphone.release();
            throw error;
        }
    }

    @Override public void capture(File file, IntConsumer elapsed) throws IOException {
        short[] pcm = new short[WaveAudio.MAX_SAMPLES];
        int count = 0;
        try {
            while (!stopping && !Thread.currentThread().isInterrupted() && count < pcm.length) {
                int read = microphone.read(pcm, count, Math.min(1600, pcm.length - count));
                if (read < 0) throw new IOException("Ошибка микрофона " + read);
                int previousSecond = count / RATE;
                count += read;
                if (count / RATE != previousSecond && !stopping) elapsed.accept(count / RATE);
            }
        } finally {
            try { microphone.stop(); }
            catch (IllegalStateException ignored) { }
            finally { microphone.release(); }
        }
        if (count < 320) throw new IOException("Запись слишком короткая.");
        WaveAudio.write(file, pcm, count);
    }

    @Override public void stop() { stopping = true; }
}
