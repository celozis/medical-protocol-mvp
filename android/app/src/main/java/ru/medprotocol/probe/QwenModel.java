package ru.medprotocol.probe;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class QwenModel {
    private final String id;
    private final File model;
    private final String sha256;
    private final long size;
    private final String llamaVersion;
    private final String cpuArch;
    private final String systemPrompt;
    private final String grammar;
    private final String indexedGrammar;
    private final String reasoningSuffix;
    private final Set<String> fields = new HashSet<>();

    QwenModel(Context context) throws IOException, JSONException {
        this(context, null);
    }

    QwenModel(Context context, String modelId) throws IOException, JSONException {
        JSONObject config = new JSONObject(readAsset(context, "qwen/config.json"));
        id = modelId == null ? config.getString("default_model") : modelId;
        JSONObject entry = config.getJSONObject("models").optJSONObject(id);
        if (entry == null) throw new IOException("Неизвестная модель: " + id);
        model = new File(new File(context.getFilesDir(), "qwen"), entry.getString("file"));
        sha256 = entry.getString("sha256");
        size = entry.getLong("size");
        reasoningSuffix = switch (entry.getString("template")) {
            case "gguf" -> "";
            case "qwen35-no-think" -> "<think>\n\n</think>\n\n";
            case "lfm3-no-think" -> "<think></think>";
            default -> throw new IOException("Неизвестный шаблон модели: " + id);
        };
        llamaVersion = config.getString("llama_version");
        cpuArch = config.getString("cpu_arch");
        systemPrompt = config.getString("system_prompt");
        grammar = readAsset(context, "qwen/response.gbnf");
        indexedGrammar = readAsset(context, "qwen/indexed.gbnf");
        JSONArray ids = config.getJSONArray("field_ids");
        for (int index = 0; index < ids.length(); index++) fields.add(ids.getString(index));
    }

    String filename() { return model.getName(); }
    String id() { return id; }
    String displayName() { return TrialModels.displayName(id); }

    boolean isReady() { return model.isFile() && model.length() == size; }

    void importWeights(InputStream input, IntConsumer progress) throws IOException {
        if (input == null) throw new IOException("Не удалось открыть файл модели.");
        File directory = model.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Не удалось создать папку модели.");
        }
        File candidate = new File(directory, filename() + ".part");
        if (directory.getUsableSpace() + candidate.length() < size) {
            throw new IOException("Недостаточно места для импорта " + filename() + ".");
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 недоступен.", error);
        }
        try {
            try (OutputStream out = Files.newOutputStream(candidate.toPath())) {
                byte[] chunk = new byte[1024 * 1024];
                long copied = 0;
                int previousPercent = 0;
                int count;
                while ((count = input.read(chunk)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Импорт остановлен.");
                    copied += count;
                    if (copied > size) throw wrongWeights();
                    digest.update(chunk, 0, count);
                    out.write(chunk, 0, count);
                    int percent = (int) (100 * copied / size);
                    if (percent >= previousPercent + 5) {
                        progress.accept(percent);
                        previousPercent = percent;
                    }
                }
                if (copied != size || !MessageDigest.isEqual(digest.digest(), shaBytes())) throw wrongWeights();
            }
            Files.move(candidate.toPath(), model.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(candidate.toPath());
        }
    }

    QwenNative.Session open(Consumer<String> progress) throws IOException {
        if (!isReady()) throw new IOException("Сначала импортируйте " + filename() + ".");
        progress.accept("Загрузка " + displayName() + "…");
        return QwenNative.open(model, reasoningSuffix);
    }

    private QwenLabeler.Output complete(QwenNative.Session session, String prompt, String text, String constraint,
                                       Consumer<String> progress) throws IOException {
        if (text.indexOf('\0') >= 0 || text.contains("<|im_start|>") || text.contains("<|im_end|>")
                || text.contains("<|endoftext|>")
                || (!reasoningSuffix.isEmpty() && (text.contains("<think>") || text.contains("</think>")))) {
            throw new IOException("Удалите из проверенного текста служебные метки Qwen.");
        }
        return session.run(prompt, text, constraint, progress);
    }

    QwenLabeler.Output completeBlock(QwenNative.Session session, String prompt, String text, boolean indexed,
                                     Consumer<String> progress) throws IOException {
        return complete(session, prompt, text, indexed ? indexedGrammar : grammar, progress);
    }

    JSONObject label(String text, Consumer<String> progress) throws IOException, JSONException {
        QwenLabeler labeler = new QwenLabeler(systemPrompt, grammar, fields, (prompt, input, constraint, status) -> {
            try (QwenNative.Session session = open(status)) {
                return complete(session, prompt, input, constraint, status);
            }
        });
        QwenLabeler.Labeling labeling = labeler.label(text, progress);
        return timings(labeling.metrics(), false).put("format", "medical-protocol-qwen-probe")
            .put("finish_reason", "stop").put("text", text).put("markup", labeling.markup());
    }

    JSONObject timings(QwenLabeler.Output timing, boolean indexed) throws JSONException {
        return new JSONObject().put("model", filename()).put("model_id", id)
            .put("model_sha256", sha256).put("llama_version", llamaVersion).put("backend", "CPU")
            .put("cpu_arch", cpuArch)
            .put("threads", QwenNative.THREADS).put("context_tokens", QwenNative.CONTEXT)
            .put("batch_tokens", QwenNative.BATCH_SIZE).put("microbatch_tokens", QwenNative.BATCH_SIZE)
            .put("max_output_tokens", QwenNative.MAX_TOKENS).put("temperature", 0)
            .put("grammar", indexed ? "protocol-indexed-schema" : "protocol-quote-schema")
            .put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
            .put("android", android.os.Build.VERSION.RELEASE)
            .put("load_ms", timing.loadMs()).put("prefill_ms", timing.prefillMs())
            .put("first_token_after_load_ms", timing.firstTokenMs()).put("generation_ms", timing.generationMs())
            .put("prompt_tokens", timing.promptTokens()).put("output_tokens", timing.outputTokens());
    }

    private IOException wrongWeights() {
        return new IOException("Размер или SHA-256 не совпадает. Выберите " + filename() + " из проекта.");
    }

    private byte[] shaBytes() {
        byte[] bytes = new byte[sha256.length() / 2];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) Integer.parseInt(sha256.substring(index * 2, index * 2 + 2), 16);
        }
        return bytes;
    }

    private static String readAsset(Context context, String path) throws IOException {
        try (InputStream in = context.getAssets().open(path); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toString("UTF-8");
        }
    }
}
