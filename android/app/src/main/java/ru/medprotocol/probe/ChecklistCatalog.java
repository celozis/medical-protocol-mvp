package ru.medprotocol.probe;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ChecklistCatalog {
    record Item(String id, String title, String prompt, String hint, boolean question) {}
    record Gate(String id, String question, String negative, boolean missingOnNo) {}
    record Group(String title, Gate gate, boolean collapsed, boolean binary, boolean compact, List<Item> items) {}
    record Section(String title, String shortTitle, Gate gate, List<Item> items, List<Group> groups) {
        String firstItemId() { return items.get(0).id(); }
    }

    final List<Section> sections;
    final List<Item> items;
    private final Map<String, Item> byId = new LinkedHashMap<>();
    private final Map<String, Integer> sectionPositions = new LinkedHashMap<>();
    private final Set<String> gates = new HashSet<>();

    private ChecklistCatalog(JSONArray source) throws JSONException {
        List<Section> groups = new ArrayList<>();
        List<Item> ordered = new ArrayList<>();
        for (int i = 0; i < source.length(); i++) {
            JSONObject group = source.getJSONObject(i);
            JSONArray entries = group.getJSONArray("items");
            List<Item> members = new ArrayList<>();
            for (int j = 0; j < entries.length(); j++) {
                JSONArray entry = entries.getJSONArray(j);
                Item item = new Item(entry.getString(0), entry.getString(1), entry.getString(2),
                    entry.optString(3, group.optString("hint")), group.optBoolean("questions"));
                if (byId.put(item.id(), item) != null) {
                    throw new JSONException("Duplicate checklist item: " + item.id());
                }
                sectionPositions.put(item.id(), i);
                members.add(item);
                ordered.add(item);
            }
            String title = group.getString("section");
            groups.add(new Section(title, group.optString("shortTitle", title), gate(group),
                Collections.unmodifiableList(members), groups(group, members)));
        }
        sections = Collections.unmodifiableList(groups);
        items = Collections.unmodifiableList(ordered);
    }

    static ChecklistCatalog load(Context context) throws IOException, JSONException {
        try (InputStream input = context.getAssets().open("preop-checklist.json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return new ChecklistCatalog(new JSONArray(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
        }
    }

    Item item(String id) { return byId.get(id); }
    int sectionIndex(String itemId) { return sectionPositions.getOrDefault(itemId, -1); }
    boolean hasGate(String id) { return gates.contains(id); }

    private Gate gate(JSONObject owner) throws JSONException {
        if (!owner.has("gate")) return null;
        JSONObject entry = owner.getJSONObject("gate");
        String id = entry.getString("id");
        if (!gates.add(id)) throw new JSONException("Duplicate checklist decision: " + id);
        return new Gate(id, entry.getString("question"), entry.getString("no"), entry.optBoolean("missingOnNo"));
    }

    private List<Group> groups(JSONObject section, List<Item> members) throws JSONException {
        if (!section.has("groups")) {
            return Collections.singletonList(new Group("", null, false, false, false, Collections.unmodifiableList(members)));
        }
        JSONArray definitions = section.getJSONArray("groups");
        Set<String> remaining = new HashSet<>();
        for (Item item : members) remaining.add(item.id());
        List<Group> groups = new ArrayList<>();
        for (int i = 0; i < definitions.length(); i++) {
            JSONObject group = definitions.getJSONObject(i);
            JSONArray fields = group.getJSONArray("fields");
            List<Item> items = new ArrayList<>();
            for (int j = 0; j < fields.length(); j++) {
                String id = fields.getString(j);
                if (!remaining.remove(id)) throw new JSONException("Invalid grouped checklist item: " + id);
                items.add(byId.get(id));
            }
            groups.add(new Group(group.optString("title"), gate(group), group.optBoolean("collapsed"),
                group.optBoolean("binary"), group.optBoolean("compact"), Collections.unmodifiableList(items)));
        }
        if (!remaining.isEmpty()) throw new JSONException("Missing grouped checklist items");
        return Collections.unmodifiableList(groups);
    }
}
