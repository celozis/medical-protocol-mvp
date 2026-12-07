package ru.medprotocol.probe;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keeps one microphone fragment attached to the item where recording started. */
final class ChecklistCapture {
    enum State { IDLE, RECORDING, RECOGNIZING, FAILED }

    interface Listener {
        void captureChanged();
        void captureSeconds(int seconds);
        void captured(String itemId, String transcript);
    }

    private final ChecklistAudio audio;
    private final File cache;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ChecklistAudio.Recording recording;
    private State state = State.IDLE;
    private File retryFile;
    private String itemId;
    private volatile boolean closed;

    ChecklistCapture(ChecklistAudio audio, File cache, Listener listener) {
        this.audio = audio;
        this.cache = cache;
        this.listener = listener;
    }

    State state() { return state; }
    boolean canRetry() { return retryFile != null; }

    void start(String id) throws Exception {
        // Allocate before opening the microphone so an unwritable cache cannot leak the recorder.
        File file = File.createTempFile("preop-fragment-", ".wav", cache);
        ChecklistAudio.Recording current;
        try {
            current = audio.start();
        } catch (Exception | LinkageError error) {
            delete(file);
            throw error;
        }
        recording = current;
        itemId = id;
        update(State.RECORDING);
        worker.execute(() -> {
            try {
                current.capture(file, seconds -> main.post(() -> {
                    if (!closed && state == State.RECORDING) listener.captureSeconds(seconds);
                }));
            } catch (Exception | LinkageError error) {
                delete(file);
                failed(null, error);
                return;
            }
            main.post(() -> {
                if (!closed && state == State.RECORDING) update(State.RECOGNIZING);
            });
            recognize(file, id);
        });
    }

    void stop() {
        if (state != State.RECORDING) return;
        recording.stop();
        update(State.RECOGNIZING);
    }

    void retry() {
        File file = retryFile;
        String id = itemId;
        retryFile = null;
        update(State.RECOGNIZING);
        worker.execute(() -> recognize(file, id));
    }

    void discard() {
        if (retryFile != null) delete(retryFile);
        retryFile = null;
        update(State.IDLE);
    }

    void close() {
        closed = true;
        if (recording != null) recording.stop();
        if (retryFile != null) delete(retryFile);
        worker.shutdown();
    }

    private void recognize(File file, String id) {
        if (closed) {
            delete(file);
            return;
        }
        try {
            String text = audio.recognize(file);
            if (ChecklistSession.blank(text)) throw new IOException("Empty recognition");
            delete(file);
            main.post(() -> {
                if (closed) return;
                state = State.IDLE;
                recording = null;
                listener.captured(id, text);
            });
        } catch (Exception | LinkageError error) {
            failed(file, error);
        }
    }

    private void failed(File file, Throwable error) {
        Log.w("ChecklistCapture", "Audio operation failed", error);
        main.post(() -> {
            if (closed) {
                if (file != null) delete(file);
                return;
            }
            recording = null;
            retryFile = file;
            update(State.FAILED);
        });
    }

    private void update(State next) {
        state = next;
        listener.captureChanged();
    }

    private static void delete(File file) {
        if (!file.delete() && file.exists()) Log.w("ChecklistCapture", "Could not delete audio cache file");
    }
}
