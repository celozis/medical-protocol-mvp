package ru.medprotocol.probe;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.JsonReader;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

final class SessionFiles {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_DEPTH = 32;

    private SessionFiles() { }

    static Intent picker(String filename) {
        Intent intent = new Intent(filename == null ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
            .setType("application/json").addCategory(Intent.CATEGORY_OPENABLE);
        if (filename != null) intent.putExtra(Intent.EXTRA_TITLE, filename);
        return intent;
    }

    record Document(String json, JSONObject object) {
        boolean isChecklist() { return ChecklistSession.FORMAT.equals(object.optString("format")); }

        JSONObject conversation(Context context) throws JSONException {
            return new JSONObject(ProtocolCore.call(context, "open_session", json));
        }

        ChecklistSession checklist(ChecklistCatalog catalog) throws JSONException {
            return ChecklistSession.decode(catalog, object, true);
        }
    }

    static Document read(Context context, Uri uri) throws IOException, JSONException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("No input stream");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkSize(data.size() + count);
                data.write(buffer, 0, count);
            }
        }
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.toByteArray())).toString();
        checkStructure(json);
        return new Document(json, new JSONObject(json));
    }

    private static void checkStructure(String json) throws IOException {
        // Check the external document before handing it to the recursive Android and Python parsers.
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            int depth = 0;
            while (true) {
                switch (reader.peek()) {
                    case BEGIN_OBJECT -> { depth++; reader.beginObject(); }
                    case BEGIN_ARRAY -> { depth++; reader.beginArray(); }
                    case END_OBJECT -> { depth--; reader.endObject(); }
                    case END_ARRAY -> { depth--; reader.endArray(); }
                    case NAME -> reader.nextName();
                    case STRING, NUMBER -> reader.nextString();
                    case BOOLEAN -> reader.nextBoolean();
                    case NULL -> reader.nextNull();
                    case END_DOCUMENT -> { return; }
                }
                if (depth > MAX_DEPTH) throw new IOException("Session exceeds the JSON depth limit");
            }
        }
    }

    static void save(Context context, Uri uri, String transcript, String text, JSONObject draft) throws IOException {
        String json = ProtocolCore.call(context, "save_session", transcript, text, draft == null ? "null" : draft.toString());
        write(context, uri, json);
    }

    static void write(Context context, Uri uri, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        checkSize(data.length);
        try (OutputStream output = context.getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null) throw new IOException("No output stream");
            output.write(data);
        }
    }

    private static void checkSize(int size) throws IOException {
        if (size > MAX_BYTES) throw new IOException("Session exceeds the file size limit");
    }
}
