package ru.medprotocol.probe;

import android.content.Context;
import android.net.Uri;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

final class SessionFiles {
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    private SessionFiles() { }

    static JSONObject open(Context context, Uri uri) throws IOException, JSONException {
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
        return new JSONObject(ProtocolCore.call(context, "open_session", json));
    }

    static void save(Context context, Uri uri, String transcript, String text, JSONObject draft) throws IOException {
        String json = ProtocolCore.call(context, "save_session", transcript, text, draft == null ? "null" : draft.toString());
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
