package ru.medprotocol.probe;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class DraftModelRuntime {
    private static final ModelPreload<QwenNative.Session> preload = new ModelPreload<>(
        Executors.newSingleThreadExecutor(), SystemClock::elapsedRealtime,
        error -> Log.w("DraftModelRuntime", "Could not prepare or release the model", error));

    private DraftModelRuntime() {}

    static CompletableFuture<Void> prepare(Context context, String id) {
        Context app = context.getApplicationContext();
        if (!TrialModels.enabled(app)) return CompletableFuture.completedFuture(null);
        return preload.prepare(id, () -> new QwenModel(app, id).open(message -> {}));
    }

    static void clear(Context context) {
        if (TrialModels.enabled(context)) preload.clear();
    }

    static void discardIdle(Context context) throws Exception {
        if (TrialModels.enabled(context)) preload.discardIdle();
    }

    static <R> R use(QwenModel model, Consumer<String> progress,
                     ModelPreload.Work<QwenNative.Session, R> work) throws Exception {
        return preload.use(model.id(), () -> model.open(progress),
            () -> progress.accept("Подготовка " + model.displayName() + "…"), work);
    }

    static JSONObject timings(JSONObject report, QwenModel model, ModelPreload.Timing timing) throws JSONException {
        return report.put("model_name", model.displayName()).put("model_id", model.id())
            .put("preload_state", timing.state()).put("background_load_ms", timing.backgroundLoadMs())
            .put("wait_for_model_ms", timing.waitMs()).put("foreground_model_loads", timing.foregroundLoads());
    }
}
