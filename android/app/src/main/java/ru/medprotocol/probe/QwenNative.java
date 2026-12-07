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
        void stage(int stage, int processed, int total) throws IOException;
    }

    private static native long openSession(byte[] modelPath, int context, int threads, int batchSize,
                                           byte[] reasoningSuffix) throws IOException;
    private static native void closeSession(long handle);
    private static native byte[] generate(long handle, byte[] prompt, byte[] text, byte[] grammar,
                                          int maxTokens, Progress progress,
                                          long[] metrics) throws IOException;

    static Session open(File model, String reasoningSuffix) throws IOException {
        checkInterrupted();
        long handle = openSession(utf8(model.getAbsolutePath()), CONTEXT, THREADS, BATCH_SIZE, utf8(reasoningSuffix));
        if (handle == 0) throw new IOException("Не удалось загрузить модель.");
        return new Session(handle);
    }

    static final class Session implements AutoCloseable {
        private long handle;

        private Session(long handle) {
            this.handle = handle;
        }

        QwenLabeler.Output run(String prompt, String text, String grammar, Consumer<String> progress)
                throws IOException {
            if (handle == 0) throw new IOException("Сеанс модели закрыт.");
            checkInterrupted();
            long[] metrics = new long[FINISHED + 1];
            byte[] response = generate(handle, utf8(prompt), utf8(text), utf8(grammar), MAX_TOKENS,
                    (stage, processed, total) -> {
                checkInterrupted();
                if (stage == PREFILL_STAGE) {
                    progress.accept(processed == 0 ? "Обработка проверенного текста…"
                        : "Обработка проверенного текста: " + processed + " из " + total + " токенов");
                } else {
                    progress.accept(processed == 0 ? "Формирование разметки…"
                        : "Формирование разметки: " + processed + " токенов");
                }
            }, metrics);
            checkInterrupted();
            if (response == null) throw new IOException("Не удалось получить ответ Qwen.");
            return new QwenLabeler.Output(new String(response, StandardCharsets.UTF_8),
                metrics[LOAD_MS], metrics[PREFILL_MS], metrics[FIRST_TOKEN_MS], metrics[GENERATION_MS],
                (int) metrics[PROMPT_TOKENS], (int) metrics[OUTPUT_TOKENS], metrics[FINISHED] == 1);
        }

        @Override public void close() {
            if (handle != 0) {
                closeSession(handle);
                handle = 0;
            }
        }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Разметка остановлена.");
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
