package ru.medprotocol.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Runs the real CPU models against a separately supplied fictional WAV and its checked text. */
public final class DraftControlRunner extends Instrumentation {
    private Bundle arguments;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override public void onStart() {
        Bundle terminal = new Bundle();
        try {
            Context app = getTargetContext().getApplicationContext();
            File directory = app.getFilesDir();
            String mode = arguments.getString("mode", "full");
            if ("checklist".equals(mode)) {
                new ChecklistScreenChecks(this).run();
                terminal.putString("stream", "\nChecklist screen checks passed.\n");
                finish(Activity.RESULT_OK, terminal);
                return;
            }
            String fixture = name("fixture", "draft-control");
            String reportName = name("report", "draft-control-result");
            String asr = arguments.getString("asr");
            String llm = arguments.getString("llm");
            String profile = arguments.getString("profile");
            File weights = new File(directory, name("weights", "benchmark-unused"));
            if ("import".equals(mode)) {
                QwenModel model = new QwenModel(app, llm);
                ModelExecution.run(() -> {
                    try (var file = Files.newInputStream(weights.toPath())) {
                        model.importWeights(file, percent -> progress("Импорт " + percent + "%"));
                    }
                    return null;
                });
                terminal.putString("stream", "\nWeights verified and imported.\n");
                finish(Activity.RESULT_OK, terminal);
                return;
            }
            if (!mode.equals("asr") && !mode.equals("draft") && !mode.equals("full") && !mode.equals("session")) {
                throw new IllegalArgumentException("Unknown benchmark mode");
            }
            boolean verified = "verified".equals(arguments.getString("input", "verified"));
            long started = SystemClock.elapsedRealtime();
            JSONObject recognition = mode.equals("asr") || mode.equals("full") ? ModelExecution.run(() ->
                GigaAm.recognize(app, new File(directory, fixture + ".wav"), asr, this::progress)) : null;
            JSONObject result = new JSONObject().put("recognition", recognition);
            if ("session".equals(mode)) {
                if (!TrialModels.enabled(app)) throw new IllegalArgumentException("Session timing requires the trial APK");
                QwenModel model = new QwenModel(app, llm == null ? TrialModels.selected(app) : llm);
                prepareIfRequested(app, model.id());
                result = DraftModelRuntime.use(model, this::progress,
                    (session, timing) -> DraftModelRuntime.timings(new JSONObject(), model, timing));
            } else if (!"asr".equals(mode)) {
                long inputStarted = SystemClock.elapsedRealtime();
                String checked = verified || recognition == null
                    ? new String(Files.readAllBytes(new File(directory, fixture + "-verified.txt").toPath()),
                        StandardCharsets.UTF_8).trim()
                    : recognition.getString("text");
                long inputMs = SystemClock.elapsedRealtime() - inputStarted;
                prepareIfRequested(app, llm == null ? TrialModels.selected(app) : llm);
                result = ProtocolCore.generateDraft(app, checked, llm, profile, this::progress)
                    .put("recognition", recognition)
                    .put("draft_input", verified || recognition == null ? "verified" : "recognition");
                long asrMs = recognition == null ? 0 : Math.round(recognition.getDouble("total_seconds") * 1000);
                long automaticMs = asrMs + result.getLong("draft_ms");
                result.put("automatic_ms", automaticMs).put("review_ms", inputMs)
                    .put("total_with_review_ms", automaticMs + inputMs);
            }
            result.put("mode", mode).put("fixture", fixture)
                .put("profile", profile == null ? "default" : profile)
                .put("elapsed_ms", SystemClock.elapsedRealtime() - started)
                .put("peak_rss_kib", peakRss())
                .put("airplane_mode", Settings.Global.getInt(app.getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
                .put("wifi_on", Settings.Global.getInt(app.getContentResolver(), Settings.Global.WIFI_ON, -1))
                .put("android", android.os.Build.VERSION.RELEASE)
                .put("device", android.os.Build.MODEL)
                .put("apk_version", app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName);
            File output = new File(directory, reportName + ".json");
            File pending = new File(directory, reportName + ".json.part");
            try {
                Files.write(pending.toPath(), result.toString(2).getBytes(StandardCharsets.UTF_8));
                Files.move(pending.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending.toPath());
            }
            terminal.putString("stream", "\nDraft control report saved.\n");
            finish(Activity.RESULT_OK, terminal);
        } catch (Throwable error) {
            terminal.putString("stream", "\nDraft control failed. " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, terminal);
        }
    }

    private void prepareIfRequested(Context app, String modelId) throws Exception {
        if ("ready".equals(arguments.getString("preload"))) {
            if (!TrialModels.enabled(app)) throw new IllegalArgumentException("Preload requires the trial APK");
            DraftModelRuntime.prepare(app, modelId).get();
        }
    }

    private String name(String key, String defaultValue) {
        String value = arguments.getString(key, defaultValue);
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")) {
            throw new IllegalArgumentException("Invalid benchmark " + key);
        }
        return value;
    }

    private static long peakRss() {
        try (var reader = new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.startsWith("VmHWM:")) return Long.parseLong(line.replaceAll("[^0-9]", ""));
            }
        } catch (java.io.IOException ignored) {
            // Some Android versions restrict /proc access.
        }
        return -1;
    }

    private void progress(String message) {
        Bundle update = new Bundle();
        update.putString("stream", message + "\n");
        sendStatus(1, update);
    }
}
