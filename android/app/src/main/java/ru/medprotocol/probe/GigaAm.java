package ru.medprotocol.probe;

import ai.onnxruntime.*;
import android.content.Context;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Consumer;

/** CPU-only GigaAM v3 CTC with optional native or restored punctuation. */
public final class GigaAm {
    private static final String PREPROCESSOR = "gigaam_v3_conv.onnx";

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[1024 * 1024]; int n;
            while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    private static JSONObject manifest(Context context) throws Exception {
        try (InputStream in = context.getAssets().open("generated/manifest.json")) {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) != -1) data.write(buffer, 0, n);
            return new JSONObject(data.toString("UTF-8"));
        }
    }

    private static void prepare(Context context, File directory, JSONObject entries, Consumer<String> progress,
                                String... names) throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Не удалось создать папку моделей");
        for (String name : names) {
            if (!new File(name).getName().equals(name)) throw new IOException("Недопустимое имя модели");
            File target = new File(directory, name);
            String expected = entries.getString(name);
            if (target.isFile() && sha256(target).equals(expected)) continue;
            progress.accept("Подготовка " + name + "…");
            File partial = new File(directory, name + ".part");
            try {
                try (InputStream in = context.getAssets().open("generated/" + name);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(partial))) {
                    byte[] buffer = new byte[1024 * 1024]; int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                }
                if (!sha256(partial).equals(expected)) throw new IOException("Контрольная сумма не совпала: " + name);
                Files.move(partial.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(partial.toPath());
            }
        }
    }

    public static JSONObject recognize(Context context, File audio, Consumer<String> progress) throws Exception {
        return recognize(context, audio, null, progress);
    }

    static JSONObject recognize(Context context, File audio, String variant, Consumer<String> progress) throws Exception {
        long totalStart = SystemClock.elapsedRealtime();
        float[] waveform = WaveAudio.read(audio);
        JSONObject manifest = manifest(context);
        String id = variant == null ? manifest.getString("model_id") : variant;
        JSONObject modelEntry = manifest.getJSONObject("variants").optJSONObject(id);
        if (modelEntry == null) throw new IOException("Вариант распознавания недоступен: " + id);
        String modelFile = modelEntry.getString("model");
        String vocabFile = modelEntry.getString("vocab");
        JSONObject entries = manifest.getJSONObject("files");
        File directory = new File(context.getFilesDir(), "models");
        prepare(context, directory, entries, progress, modelFile, vocabFile, PREPROCESSOR);
        Map<Integer, String> vocab = new HashMap<>(); int blank = -1;
        for (String line : Files.readAllLines(new File(directory, vocabFile).toPath(), StandardCharsets.UTF_8)) {
            int separator = line.lastIndexOf(' ');
            if (separator < 1) throw new IOException("Некорректный словарь");
            String token = line.substring(0, separator);
            int tokenId = Integer.parseInt(line.substring(separator + 1));
            vocab.put(tokenId, token);
            if (token.equals("<blk>")) blank = tokenId;
        }
        if (blank < 0) throw new IOException("Нет blank-токена");
        progress.accept("Загрузка GigaAM · CPU · 4 потока…");
        long loadStart = SystemClock.elapsedRealtime();
        OrtEnvironment environment = OrtEnvironment.getEnvironment();
        StringBuilder text = new StringBuilder();
        org.json.JSONArray segments = new org.json.JSONArray();
        double inferenceSeconds = 0;
        long loadMs;
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(4); options.setInterOpNumThreads(1);
            try (OrtSession preprocessing = environment.createSession(new File(directory, PREPROCESSOR).toString(), options);
                 OrtSession model = environment.createSession(new File(directory, modelFile).toString(), options)) {
                loadMs = SystemClock.elapsedRealtime() - loadStart;
                for (int start = 0; start < waveform.length;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Операция остановлена");
                    int end = CtcDecoder.chunkEnd(waveform, start);
                    // A very short tail is padded for the 320-sample feature window, without discarding audio.
                    float[] chunk = Arrays.copyOfRange(waveform, start, Math.max(end, start + 320));
                    progress.accept(String.format(Locale.ROOT, "Распознавание %.1f–%.1f с из %.1f с…", start / 16000., end / 16000., waveform.length / 16000.));
                    long begin = SystemClock.elapsedRealtime();
                    try (OnnxTensor samples = OnnxTensor.createTensor(environment, new float[][] {chunk});
                         OnnxTensor lengths = OnnxTensor.createTensor(environment, new long[] {chunk.length});
                         OrtSession.Result features = preprocessing.run(inputs("waveforms", samples, "waveforms_lens", lengths))) {
                        OnnxTensor featureTensor = (OnnxTensor) features.get("features").orElseThrow();
                        OnnxTensor featureLengthTensor = (OnnxTensor) features.get("features_lens").orElseThrow();
                        long featureLength = ((long[]) featureLengthTensor.getValue())[0];
                        try (OrtSession.Result output = model.run(inputs("features", featureTensor, "feature_lengths", featureLengthTensor))) {
                            float[][] scores = ((float[][][]) output.get("log_probs").orElseThrow().getValue())[0];
                            String part = CtcDecoder.decode(scores, (int) ((featureLength - 1) / 4 + 1), vocab, blank);
                            if (text.length() > 0 && !part.isEmpty()) text.append(' ');
                            text.append(part);
                            segments.put(new JSONObject().put("start", start / 16000.).put("end", end / 16000.).put("text", part));
                        }
                    }
                    inferenceSeconds += (SystemClock.elapsedRealtime() - begin) / 1000.;
                    start = end;
                }
            }
        }
        String transcript = text.toString();
        String checkedText = transcript;
        String punctuationStatus = modelEntry.has("punctuation") ? "skipped" : "none";
        String punctuationError = null;
        double punctuationSeconds = 0;
        if (modelEntry.has("punctuation") && !transcript.isEmpty()) {
            long punctuationStart = SystemClock.elapsedRealtime();
            try {
                progress.accept("Расстановка знаков препинания…");
                org.json.JSONArray files = modelEntry.getJSONArray("punctuation");
                prepare(context, directory, entries, progress, files.getString(0), files.getString(1), files.getString(2));
                checkedText = RuPunct.restore(directory, transcript, environment);
                punctuationStatus = "ok";
            } catch (InterruptedException error) {
                throw error;
            } catch (Exception error) {
                punctuationStatus = "error";
                punctuationError = error.getClass().getSimpleName();
            }
            punctuationSeconds = (SystemClock.elapsedRealtime() - punctuationStart) / 1000.;
        }
        double duration = waveform.length / 16000.;
        return new JSONObject().put("format", "medical-protocol-android-probe").put("version", 1)
            .put("transcript", transcript).put("text", checkedText).put("segments", segments)
            .put("source", audio.getName()).put("model_id", id).put("model_sha256", entries.getString(modelFile))
            .put("model_revision", manifest.getString("revision"))
            .put("punctuation_status", punctuationStatus).put("punctuation_seconds", punctuationSeconds)
            .put("punctuation_error", punctuationError)
            .put("punctuation_sha256", modelEntry.has("punctuation") ? entries.getString("rupunct_small_int8.onnx") : null)
            .put("runtime", "onnxruntime-android 1.23.2").put("backend", "CPU").put("threads", 4)
            .put("preprocessor", "onnx-asr 0.12.0 gigaam_v3_conv.onnx")
            .put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
            .put("android", android.os.Build.VERSION.RELEASE)
            .put("audio_seconds", duration).put("load_seconds", loadMs / 1000.)
            .put("asr_seconds", inferenceSeconds).put("rtf", inferenceSeconds / duration)
            .put("total_seconds", (SystemClock.elapsedRealtime() - totalStart) / 1000.);
    }

    private static Map<String, OnnxTensor> inputs(String first, OnnxTensor a, String second, OnnxTensor b) {
        Map<String, OnnxTensor> map = new HashMap<>(); map.put(first, a); map.put(second, b); return map;
    }
}
