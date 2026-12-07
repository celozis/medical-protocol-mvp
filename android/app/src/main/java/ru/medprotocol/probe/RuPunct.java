package ru.medprotocol.probe;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Restores punctuation and case while copying the source words back verbatim. */
final class RuPunct {
    private static final int WINDOW_TOKENS = 256;
    private static final int OVERLAP_WORDS = 16;
    private static final Pattern WORD = Pattern.compile("\\S+");

    static String restore(File directory, String text, OrtEnvironment environment) throws Exception {
        JSONObject tokenizer = json(directory, "rupunct-tokenizer.json");
        JSONObject model = tokenizer.getJSONObject("model");
        JSONObject normalizer = tokenizer.getJSONObject("normalizer");
        if (!"WordPiece".equals(model.getString("type")) || !"BertNormalizer".equals(normalizer.getString("type"))
                || normalizer.getBoolean("lowercase") || normalizer.getBoolean("strip_accents")
                || !normalizer.getBoolean("clean_text") || !normalizer.getBoolean("handle_chinese_chars")
                || !"BertPreTokenizer".equals(tokenizer.getJSONObject("pre_tokenizer").getString("type"))
                || !"##".equals(model.getString("continuing_subword_prefix"))) {
            throw new IOException("Неизвестный токенизатор пунктуации.");
        }
        JSONObject vocab = model.getJSONObject("vocab");
        JSONObject labels = json(directory, "rupunct-config.json").getJSONObject("id2label");
        String[] labelNames = new String[labels.length()];
        for (int i = 0; i < labelNames.length; i++) labelNames[i] = labels.getString(Integer.toString(i));

        List<String> words = new ArrayList<>();
        List<int[]> tokens = new ArrayList<>();
        Matcher matcher = WORD.matcher(text);
        while (matcher.find()) {
            String word = matcher.group();
            words.add(word);
            tokens.add(encode(word, vocab, model.getString("unk_token"), model.getInt("max_input_chars_per_word")));
        }
        if (words.isEmpty()) return text;

        int[] bestDistance = new int[words.size()];
        Arrays.fill(bestDistance, -1);
        int[] predictions = new int[words.size()];
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            try (OrtSession session = environment.createSession(new File(directory, "rupunct_small_int8.onnx").getPath(),
                    options)) {
                for (int first = 0; ; ) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    int end = first, tokenCount = 0;
                    while (end < words.size() && tokenCount + tokens.get(end).length <= WINDOW_TOKENS - 2) {
                        tokenCount += tokens.get(end++).length;
                    }
                    if (end == first) throw new IOException("Слишком длинное слово для расстановки знаков.");
                    long[] input = new long[tokenCount + 2];
                    input[0] = vocab.getInt("[CLS]");
                    input[input.length - 1] = vocab.getInt("[SEP]");
                    int offset = 1;
                    for (int word = first; word < end; word++) {
                        for (int token : tokens.get(word)) input[offset++] = token;
                    }
                    float[][] scores = predict(environment, session, input);
                    offset = 1;
                    for (int word = first; word < end; word++) {
                        int length = tokens.get(word).length;
                        int distance = Math.min(offset - 1, tokenCount - offset - length + 1);
                        if (distance > bestDistance[word]) {
                            bestDistance[word] = distance;
                            predictions[word] = argmax(scores[offset]);
                        }
                        offset += length;
                    }
                    if (end == words.size()) break;
                    first = end - Math.min(OVERLAP_WORDS, (end - first) / 2);
                }
            }
        }
        StringBuilder restored = new StringBuilder(text.length());
        for (int i = 0; i < words.size(); i++) {
            if (i > 0) restored.append(' ');
            appendLabel(restored, words.get(i), labelNames[predictions[i]]);
        }
        return restored.toString();
    }

    private static JSONObject json(File directory, String name) throws Exception {
        return new JSONObject(new String(Files.readAllBytes(new File(directory, name).toPath()),
            StandardCharsets.UTF_8));
    }

    static int[] encode(String word, JSONObject vocab, String unknownToken, int maxLength) throws Exception {
        List<Integer> tokens = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        int unknown = vocab.getInt(unknownToken);
        for (int offset = 0; offset < word.length(); ) {
            int character = word.codePointAt(offset);
            offset += Character.charCount(character);
            int type = Character.getType(character);
            if (character == 0 || character == 0xfffd || type == Character.CONTROL || type == Character.FORMAT) {
                continue;
            }
            if (isPunctuation(character, type) || Character.UnicodeScript.of(character) == Character.UnicodeScript.HAN) {
                addPieces(plain, vocab, unknown, maxLength, tokens);
                plain.setLength(0);
                tokens.add(vocab.optInt(new String(Character.toChars(character)), unknown));
            } else {
                plain.appendCodePoint(character);
            }
        }
        addPieces(plain, vocab, unknown, maxLength, tokens);
        if (tokens.isEmpty()) tokens.add(unknown);
        int[] result = new int[tokens.size()];
        for (int i = 0; i < result.length; i++) result[i] = tokens.get(i);
        return result;
    }

    private static boolean isPunctuation(int c, int type) {
        return (c >= 33 && c <= 47) || (c >= 58 && c <= 64) || (c >= 91 && c <= 96) || (c >= 123 && c <= 126)
            || type == Character.CONNECTOR_PUNCTUATION || type == Character.DASH_PUNCTUATION
            || type == Character.START_PUNCTUATION || type == Character.END_PUNCTUATION
            || type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION
            || type == Character.OTHER_PUNCTUATION;
    }

    private static void addPieces(StringBuilder value, JSONObject vocab, int unknown, int maxLength,
                                  List<Integer> tokens) {
        if (value.length() == 0) return;
        if (value.codePointCount(0, value.length()) > maxLength) {
            tokens.add(unknown);
            return;
        }
        List<Integer> pieces = new ArrayList<>();
        for (int start = 0; start < value.length(); ) {
            int end = value.length(), id = -1;
            while (end > start) {
                String text = (start == 0 ? "" : "##") + value.substring(start, end);
                id = vocab.optInt(text, -1);
                if (id >= 0) break;
                end = value.offsetByCodePoints(end, -1);
            }
            if (id < 0) {
                tokens.add(unknown);
                return;
            }
            pieces.add(id);
            start = end;
        }
        tokens.addAll(pieces);
    }

    private static float[][] predict(OrtEnvironment environment, OrtSession session, long[] input)
            throws Exception {
        long[] attention = new long[input.length];
        Arrays.fill(attention, 1);
        try (OnnxTensor ids = OnnxTensor.createTensor(environment, new long[][] {input});
             OnnxTensor mask = OnnxTensor.createTensor(environment, new long[][] {attention});
             OnnxTensor types = OnnxTensor.createTensor(environment, new long[][] {new long[input.length]})) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", ids);
            inputs.put("attention_mask", mask);
            inputs.put("token_type_ids", types);
            try (OrtSession.Result output = session.run(inputs)) {
                return ((float[][][]) output.get("logits").orElseThrow().getValue())[0];
            }
        }
    }

    private static int argmax(float[] values) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[best]) best = i;
        }
        return best;
    }

    static void appendLabel(StringBuilder out, String word, String label) {
        int separator = label.lastIndexOf('_');
        String casing = label.substring(0, separator);
        int first = Character.charCount(word.codePointAt(0));
        out.append(switch (casing) {
            case "UPPER" -> word.substring(0, first).toUpperCase(Locale.ROOT) + word.substring(first);
            case "UPPER_TOTAL" -> word.toUpperCase(Locale.ROOT);
            default -> word;
        });
        out.append(switch (label.substring(separator + 1)) {
            case "PERIOD" -> ".";
            case "COMMA" -> ",";
            case "QUESTION" -> "?";
            case "TIRE" -> " —";
            case "VOSKL" -> "!";
            case "DVOETOCHIE" -> ":";
            case "PERIODCOMMA" -> ";";
            case "DEFIS" -> "-";
            case "QUESTIONVOSKL" -> "?!";
            case "MNOGOTOCHIE" -> "…";
            default -> "";
        });
    }
}
