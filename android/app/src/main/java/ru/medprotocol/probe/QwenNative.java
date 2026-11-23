package ru.medprotocol.probe;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

final class QwenNative {
    static final int CONTEXT = 4096;
    static final int THREADS = 4;
    static final int BATCH_SIZE = 256;
    static final int MAX_TOKENS = 2304;

    private static final int PREFILL_STAGE = 1;
    // The JNI metrics array is written once in this order by qwen_jni.cpp.
    private static final int LOAD_MS = 0;
    private static final int PREFILL_MS = 1;
    private static final int FIRST_TOKEN_MS = 2;
    private static final int GENERATION_MS = 3;
    private static final int PROMPT_TOKENS = 4;
    private static final int OUTPUT_TOKENS = 5;
    private static final int FINISHED = 6;

    static {
        System.loadLibrary("medprotocol_qwen");
    }

    private interface Progress {
        void stage(int stage, int processed, int total);
    }

    private static native byte[] generate(byte[] modelPath, byte[] prompt, byte[] text, byte[] grammar,
                                          int context, int threads, int batchSize, int maxTokens, Progress progress,
                                          long[] metrics) throws IOException;

    static QwenLabeler.Output run(File model, String prompt, String text, String grammar,
                                  Consumer<String> progress) throws IOException {
        progress.accept("Загрузка Qwen…");
        long[] metrics = new long[FINISHED + 1];
        byte[] response = generate(utf8(model.getAbsolutePath()), utf8(prompt), utf8(text), utf8(grammar),
            CONTEXT, THREADS, BATCH_SIZE, MAX_TOKENS, (stage, processed, total) -> {
                if (stage == PREFILL_STAGE) {
                    progress.accept(processed == 0 ? "Обработка проверенного текста…"
                        : "Обработка проверенного текста: " + processed + " из " + total + " токенов");
                } else {
                    progress.accept(processed == 0 ? "Формирование разметки…"
                        : "Формирование разметки: " + processed + " токенов");
                }
            }, metrics);
        if (response == null) throw new IOException("Не удалось получить ответ Qwen.");
        return new QwenLabeler.Output(new String(response, StandardCharsets.UTF_8),
            metrics[LOAD_MS], metrics[PREFILL_MS], metrics[FIRST_TOKEN_MS], metrics[GENERATION_MS],
            (int) metrics[PROMPT_TOKENS], (int) metrics[OUTPUT_TOKENS], metrics[FINISHED] == 1);
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
