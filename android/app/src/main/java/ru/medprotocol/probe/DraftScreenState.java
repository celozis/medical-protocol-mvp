package ru.medprotocol.probe;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Holds the screen contents locally so Android only transfers an ID through Binder. */
final class DraftScreenState {
    final String id;
    private final AtomicFile file;

    DraftScreenState(Context context, String savedId) {
        id = savedId == null ? UUID.randomUUID().toString() : savedId;
        file = new AtomicFile(new File(context.getCacheDir(), "draft-screen-" + id + ".json"));
    }

    JSONObject read() throws IOException, JSONException {
        return new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
    }

    void write(String transcript, String text, JSONObject report) throws IOException, JSONException {
        byte[] data = new JSONObject().put("transcript", transcript).put("text", text)
            .put("report", report == null ? JSONObject.NULL : report).toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream output = file.startWrite();
        try {
            output.write(data);
            file.finishWrite(output);
        } catch (IOException error) {
            file.failWrite(output);
            throw error;
        }
    }

    void delete() {
        file.delete();
    }
}
