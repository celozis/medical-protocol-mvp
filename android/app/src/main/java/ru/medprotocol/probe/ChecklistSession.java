package ru.medprotocol.probe;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class ChecklistSession {
    static final String FORMAT = "medical-protocol-android-checklist";
    private static final int VERSION = 2;

    record Progress(int filled, int total) {
        Progress plus(Progress other) { return new Progress(filled + other.filled, total + other.total); }
        int percent() { return total == 0 ? -1 : (100 * filled + total / 2) / total; }
    }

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

        boolean hasData() { return notApplicable || !blank(text) || !transcripts.isEmpty(); }
    }

    final ChecklistCatalog catalog;
    final String itemId;
    final boolean summary;
    final boolean exported;
    private final Map<String, Answer> answers;
    private final Map<String, Boolean> decisions;

    private ChecklistSession(ChecklistCatalog catalog, String itemId, boolean summary, boolean exported,
                             Map<String, Answer> answers, Map<String, Boolean> decisions) {
        this.catalog = catalog;
        this.itemId = itemId;
        this.summary = summary;
        this.exported = exported;
        this.answers = answers;
        this.decisions = decisions;
    }

    static ChecklistSession start(ChecklistCatalog catalog) {
        return new ChecklistSession(catalog, catalog.items.get(0).id(), false, false,
            Collections.emptyMap(), Collections.emptyMap());
    }

    ChecklistSession at(String id, boolean showSummary) {
        if (itemId.equals(id) && summary == showSummary) return this;
        return new ChecklistSession(catalog, id, showSummary, false, answers, decisions);
    }

    ChecklistSession markExported() {
        return new ChecklistSession(catalog, itemId, summary, true, answers, decisions);
    }

    Answer answer(String id) { return answers.getOrDefault(id, Answer.EMPTY); }

    ChecklistSession withAnswer(String id, Answer answer) {
        if (answer.equals(answer(id))) return this;
        Map<String, Answer> updated = new LinkedHashMap<>(answers);
        updated.put(id, answer);
        return new ChecklistSession(catalog, itemId, summary, false, updated, decisions);
    }

    Boolean decision(ChecklistCatalog.Gate gate) { return gate == null ? null : decisions.get(gate.id()); }

    ChecklistSession withDecision(ChecklistCatalog.Gate gate, Boolean value) {
        if (Objects.equals(decision(gate), value)) return this;
        Map<String, Boolean> updated = new LinkedHashMap<>(decisions);
        if (value == null) updated.remove(gate.id());
        else updated.put(gate.id(), value);
        return new ChecklistSession(catalog, itemId, summary, false, answers, updated);
    }

    boolean hasData(List<ChecklistCatalog.Item> items) {
        for (ChecklistCatalog.Item item : items) if (answer(item.id()).hasData()) return true;
        return false;
    }

    boolean hasData(ChecklistCatalog.Section section) {
        if (hasData(section.items())) return true;
        for (ChecklistCatalog.Group group : section.groups()) if (decision(group.gate()) != null) return true;
        return false;
    }

    Progress progress(ChecklistCatalog.Section section) {
        if (Boolean.FALSE.equals(decision(section.gate()))) return negative(section.gate());
        Progress result = new Progress(0, 0);
        for (ChecklistCatalog.Group group : section.groups()) result = result.plus(progress(group));
        return result;
    }

    Progress progress(ChecklistCatalog.Group group) {
        Boolean value = decision(group.gate());
        if (Boolean.FALSE.equals(value)) return negative(group.gate());
        if (group.binary() && Boolean.TRUE.equals(value)) return new Progress(1, 1);
        int total = 0;
        int filled = 0;
        for (ChecklistCatalog.Item item : group.items()) {
            Answer entry = answer(item.id());
            if (entry.notApplicable()) continue;
            total++;
            if (!blank(entry.text())) filled++;
        }
        return new Progress(filled, total);
    }

    int completion() {
        Progress result = new Progress(0, 0);
        for (ChecklistCatalog.Section section : catalog.sections) result = result.plus(progress(section));
        return result.percent();
    }

    private static Progress negative(ChecklistCatalog.Gate gate) {
        return new Progress(gate.missingOnNo() ? 0 : 1, 1);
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
            .put("decisions", new JSONObject(decisions))
            .put("resume", new JSONObject().put("item", itemId).put("summary", summary));
    }

    static ChecklistSession decode(ChecklistCatalog catalog, JSONObject source, boolean exported) throws JSONException {
        Object version = source.get("version");
        if (!FORMAT.equals(source.get("format"))
                || !(Integer.valueOf(VERSION).equals(version) || Integer.valueOf(1).equals(version))) {
            throw new JSONException("Unsupported checklist format");
        }
        JSONObject resume = source.getJSONObject("resume");
        if (!(resume.get("item") instanceof String itemId) || catalog.item(itemId) == null
                || !(resume.get("summary") instanceof Boolean summary)) throw new JSONException("Invalid resume point");
        JSONArray items = source.getJSONArray("items");
        Map<String, Answer> answers = new LinkedHashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (!(item.get("id") instanceof String id) || catalog.item(id) == null || answers.containsKey(id)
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
        Map<String, Boolean> decisions = new LinkedHashMap<>();
        if (Integer.valueOf(VERSION).equals(version)) {
            JSONObject stored = source.getJSONObject("decisions");
            for (Iterator<String> keys = stored.keys(); keys.hasNext();) {
                String key = keys.next();
                if (!catalog.hasGate(key) || !(stored.get(key) instanceof Boolean value)) {
                    throw new JSONException("Invalid checklist decision");
                }
                decisions.put(key, value);
            }
        }
        return new ChecklistSession(catalog, itemId, summary, exported, answers, decisions);
    }
}
