package ru.medprotocol.probe;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ChecklistSession {
    static final String FORMAT = "medical-protocol-android-checklist";
    private static final int VERSION = 1;

    record Answer(String text, List<String> transcripts, boolean notApplicable) {
        private static final Answer EMPTY = new Answer("", Collections.emptyList(), false);

        Answer withText(String value) { return new Answer(value, transcripts, notApplicable); }
        Answer withApplicability(boolean value) { return new Answer(text, transcripts, value); }

        Answer append(String raw) {
            List<String> originals = new ArrayList<>(transcripts);
            originals.add(raw);
            String separator = text.isEmpty() || space(text.codePointBefore(text.length())) ? "" : " ";
            return new Answer(blank(text) ? raw : text + separator + raw,
                Collections.unmodifiableList(originals), notApplicable);
        }

        int status() {
            if (notApplicable) return R.string.checklist_not_applicable;
            return blank(text) ? R.string.checklist_empty : R.string.checklist_filled;
        }
    }

    final ChecklistCatalog catalog;
    final String itemId;
    final boolean summary;
    final boolean exported;
    private final Map<String, Answer> answers;

    private ChecklistSession(ChecklistCatalog catalog, String itemId, boolean summary, boolean exported,
                             Map<String, Answer> answers) {
        this.catalog = catalog;
        this.itemId = itemId;
        this.summary = summary;
        this.exported = exported;
        this.answers = answers;
    }

    static ChecklistSession start(ChecklistCatalog catalog) {
        return new ChecklistSession(catalog, catalog.items.get(0).id(), false, false, Collections.emptyMap());
    }

    ChecklistSession at(String id, boolean showSummary) {
        if (itemId.equals(id) && summary == showSummary) return this;
        return new ChecklistSession(catalog, id, showSummary, false, answers);
    }

    ChecklistSession markExported() {
        return new ChecklistSession(catalog, itemId, summary, true, answers);
    }

    Answer answer(String id) { return answers.getOrDefault(id, Answer.EMPTY); }

    ChecklistSession withAnswer(String id, Answer answer) {
        if (answer.equals(answer(id))) return this;
        Map<String, Answer> updated = new LinkedHashMap<>(answers);
        updated.put(id, answer);
        return new ChecklistSession(catalog, itemId, summary, false, updated);
    }

    int completion() {
        int available = 0;
        int filled = 0;
        for (ChecklistCatalog.Item item : catalog.items) {
            Answer answer = answer(item.id());
            if (answer.notApplicable()) continue;
            available++;
            if (!blank(answer.text())) filled++;
        }
        return available == 0 ? -1 : (100 * filled + available / 2) / available;
    }

    static boolean blank(String text) {
        return text.codePoints().allMatch(ChecklistSession::space);
    }

    private static boolean space(int codepoint) {
        return Character.isWhitespace(codepoint) || Character.isSpaceChar(codepoint);
    }

    JSONObject encode() throws JSONException {
        JSONArray items = new JSONArray();
        for (ChecklistCatalog.Item item : catalog.items) {
            Answer answer = answer(item.id());
            items.put(new JSONObject().put("id", item.id()).put("text", answer.text())
                .put("transcripts", new JSONArray(answer.transcripts())).put("not_applicable", answer.notApplicable()));
        }
        return new JSONObject().put("format", FORMAT).put("version", VERSION).put("items", items)
            .put("resume", new JSONObject().put("item", itemId).put("summary", summary));
    }

    static ChecklistSession decode(ChecklistCatalog catalog, JSONObject source, boolean exported) throws JSONException {
        if (!FORMAT.equals(source.get("format")) || !Integer.valueOf(VERSION).equals(source.get("version"))) {
            throw new JSONException("Unsupported checklist format");
        }
        JSONObject resume = source.getJSONObject("resume");
        if (!(resume.get("item") instanceof String itemId) || catalog.indexOf(itemId) < 0
                || !(resume.get("summary") instanceof Boolean summary)) throw new JSONException("Invalid resume point");
        JSONArray items = source.getJSONArray("items");
        Map<String, Answer> answers = new LinkedHashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (!(item.get("id") instanceof String id) || catalog.indexOf(id) < 0 || answers.containsKey(id)
                    || !(item.get("text") instanceof String text)
                    || !(item.get("not_applicable") instanceof Boolean notApplicable)) {
                throw new JSONException("Invalid checklist item");
            }
            JSONArray raw = item.getJSONArray("transcripts");
            List<String> transcripts = new ArrayList<>();
            for (int j = 0; j < raw.length(); j++) {
                if (!(raw.get(j) instanceof String fragment) || blank(fragment)) {
                    throw new JSONException("Invalid transcript fragment");
                }
                transcripts.add(fragment);
            }
            answers.put(id, new Answer(text, Collections.unmodifiableList(transcripts), notApplicable));
        }
        if (answers.size() != catalog.items.size()) throw new JSONException("Incomplete checklist items");
        return new ChecklistSession(catalog, itemId, summary, exported, answers);
    }
}
