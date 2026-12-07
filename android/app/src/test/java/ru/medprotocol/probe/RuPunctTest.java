package ru.medprotocol.probe;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class RuPunctTest {
    @Test public void encodesSubwordsAndPreservesNumericSeparators() throws Exception {
        JSONObject vocab = new JSONObject().put("[UNK]", 1).put("ка", 2).put("##шель", 3)
            .put("120", 4).put("/", 5).put("80", 6);
        assertArrayEquals(new int[] {2, 3}, RuPunct.encode("кашель", vocab, "[UNK]", 100));
        assertArrayEquals(new int[] {4, 5, 6}, RuPunct.encode("120/80", vocab, "[UNK]", 100));
        assertArrayEquals(new int[] {1}, RuPunct.encode("каx", vocab, "[UNK]", 100));
    }

    @Test public void restoresPunctuationWithoutReplacingWords() {
        StringBuilder result = new StringBuilder();
        RuPunct.appendLabel(result, "аллергия", "UPPER_QUESTION");
        result.append(' ');
        RuPunct.appendLabel(result, "нет", "UPPER_PERIOD");
        result.append(' ');
        RuPunct.appendLabel(result, "120/80", "LOWER_COMMA");
        assertEquals("Аллергия? Нет. 120/80,", result.toString());
    }
}
