package ru.medprotocol.probe;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.Set;
import java.util.function.Consumer;

final class QwenLabeler {
    @FunctionalInterface
    interface Engine {
        Output generate(String prompt, String text, String grammar, Consumer<String> progress) throws IOException;
    }

    record Output(String content, long loadMs, long prefillMs, long firstTokenMs, long generationMs,
                  int promptTokens, int outputTokens, boolean finished) {}

    record Labeling(JSONObject markup, Output metrics) {}

    private final String prompt;
    private final String grammar;
    private final Set<String> fields;
    private final Engine engine;

    QwenLabeler(String prompt, String grammar, Set<String> fields, Engine engine) {
        this.prompt = prompt;
        this.grammar = grammar;
        this.fields = fields;
        this.engine = engine;
    }

    Labeling label(String text, Consumer<String> progress) throws IOException {
        if (text.trim().isEmpty()) throw new IOException("Введите короткий учебный текст.");
        Output output = engine.generate(prompt, text, grammar, progress);
        if (!output.finished()) {
            throw new IOException("Модель не завершила разметку. Попробуйте более короткий текст.");
        }
        try {
            JSONTokener input = new JSONTokener(output.content());
            Object value = input.nextValue();
            if (!(value instanceof JSONObject root) || root.length() != 1 || input.nextClean() != 0) {
                throw new JSONException("Expected a single markup object");
            }
            JSONArray items = root.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject row = items.getJSONObject(i);
                if (row.length() != 3 || !(row.get("field") instanceof String field) || !fields.contains(field)
                        || !(row.get("question") instanceof String) || !(row.get("answer") instanceof String)) {
                    throw new JSONException("Invalid markup item");
                }
            }
            return new Labeling(root, output);
        } catch (JSONException error) {
            throw new IOException("Не удалось прочитать разметку локальной модели.", error);
        }
    }
}
