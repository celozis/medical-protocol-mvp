package ru.medprotocol.probe;

import android.content.Context;
import android.os.SystemClock;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.function.Consumer;

/** Calls the same protocol rules as the desktop app, with the local native Qwen engine. */
public final class ProtocolCore {
    static JSONObject generateDraft(Context context, JSONObject recognition, long reviewMs, Consumer<String> progress)
            throws Exception {
        JSONObject outcome = generateDraft(context, recognition.getString("text"), progress);
        long draftMs = outcome.getLong("draft_ms");
        long asrMs = Math.round(recognition.getDouble("total_seconds") * 1000);
        return outcome.put("recognition", recognition).put("review_ms", reviewMs)
            .put("automatic_ms", asrMs + draftMs).put("total_with_review_ms", asrMs + reviewMs + draftMs);
    }

    static JSONObject generateDraft(Context context, String text, Consumer<String> progress) throws Exception {
        long started = SystemClock.elapsedRealtime();
        JSONObject outcome = ModelExecution.run(() -> generate(context, new QwenModel(context), text, progress));
        return outcome.put("draft_ms", SystemClock.elapsedRealtime() - started);
    }

    private static JSONObject generate(Context context, QwenModel model, String text, Consumer<String> progress)
            throws IOException, JSONException {
        if (!model.isReady()) throw new IOException(context.getString(R.string.draft_model_missing));
        Engine engine = new Engine(model, progress);
        JSONObject outcome = new JSONObject(call(context, "generate", text, engine));
        if (outcome.has("error")) throw new IOException(outcome.getString("error"));
        return outcome.put("qwen_blocks", engine.timings);
    }

    static JSONObject editField(Context context, JSONObject draft, String key, String value) throws JSONException {
        return new JSONObject(call(context, "edit_field", draft.toString(), key, value));
    }

    static String call(Context context, String method, Object... args) {
        synchronized (ProtocolCore.class) {
            if (!Python.isStarted()) Python.start(new AndroidPlatform(context.getApplicationContext()));
        }
        return Python.getInstance().getModule("android_protocol").callAttr(method, args).toString();
    }

    public static final class Engine {
        private final QwenModel model;
        private final Consumer<String> progress;
        private final JSONArray timings = new JSONArray();
        private String block = "";

        Engine(QwenModel model, Consumer<String> progress) {
            this.model = model;
            this.progress = progress;
        }

        public void blockStarted(int index, int total) {
            block = "Фрагмент " + index + " из " + total;
            progress.accept(block);
        }

        public String complete(String prompt, String text, boolean indexed) throws IOException, JSONException {
            QwenLabeler.Output result = model.completeBlock(prompt, text, indexed,
                    stage -> progress.accept(block + "\n" + stage));
            timings.put(model.timings(result, indexed));
            return new JSONObject().put("finish_reason", result.finished() ? "stop" : "length")
                .put("content", result.content()).toString();
        }
    }
}
