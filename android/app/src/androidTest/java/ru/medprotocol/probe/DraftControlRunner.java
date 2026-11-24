package ru.medprotocol.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Runs the real CPU models against a separately supplied fictional WAV and its checked text. */
public final class DraftControlRunner extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle terminal = new Bundle();
        try {
            Context app = getTargetContext().getApplicationContext();
            File directory = app.getFilesDir();
            File audio = new File(directory, "draft-control.wav");
            JSONObject recognition = ModelExecution.run(() -> GigaAm.recognize(app, audio, this::progress));
            long reviewStarted = SystemClock.elapsedRealtime();
            File correction = new File(directory, "draft-control-verified.txt");
            recognition.put("text", new String(Files.readAllBytes(correction.toPath()), StandardCharsets.UTF_8).trim());
            JSONObject result = ProtocolCore.generateDraft(app, recognition,
                SystemClock.elapsedRealtime() - reviewStarted, this::progress);
            File pending = new File(directory, "draft-control-result.json.part");
            Files.write(pending.toPath(), result.toString(2).getBytes(StandardCharsets.UTF_8));
            Files.move(pending.toPath(), new File(directory, "draft-control-result.json").toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            terminal.putString("stream", "\nDraft control report saved.\n");
            finish(Activity.RESULT_OK, terminal);
        } catch (Throwable error) {
            terminal.putString("stream", "\nDraft control failed. " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, terminal);
        }
    }

    private void progress(String message) {
        Bundle update = new Bundle();
        update.putString("stream", message + "\n");
        sendStatus(1, update);
    }
}
