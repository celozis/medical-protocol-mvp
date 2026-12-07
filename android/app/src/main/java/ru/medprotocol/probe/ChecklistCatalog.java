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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ChecklistCatalog {
    record Item(String id, String title, String prompt, String hint, boolean question) {}
    record Section(String title, List<Item> items) {}

    final List<Section> sections;
    final List<Item> items;
    private final Map<String, Integer> positions = new LinkedHashMap<>();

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
                if (positions.put(item.id(), ordered.size()) != null) {
                    throw new JSONException("Duplicate checklist item: " + item.id());
                }
                members.add(item);
                ordered.add(item);
            }
            groups.add(new Section(group.getString("section"), Collections.unmodifiableList(members)));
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

    int indexOf(String id) { return positions.getOrDefault(id, -1); }
}
