package ru.medprotocol.probe;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;

import java.io.File;
import java.util.function.IntConsumer;

interface ChecklistAudio {
    interface Recording {
        void capture(File file, IntConsumer elapsed) throws Exception;
        void stop();
    }

    boolean needsPermission();
    Recording start() throws Exception;
    String recognize(File file) throws Exception;

    static ChecklistAudio local(Context context) {
        return new ChecklistAudio() {
            @Override public boolean needsPermission() {
                return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED;
            }

            @Override public Recording start() throws Exception { return MicrophoneRecording.start(context); }

            @Override public String recognize(File file) throws Exception {
                return ModelExecution.run(() -> {
                    DraftModelRuntime.discardIdle(context);
                    return GigaAm.recognize(context, file, "gigaam-e2e-ctc", ignored -> {})
                        .getString("transcript");
                });
            }
        };
    }
}
