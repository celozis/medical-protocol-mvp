package ru.medprotocol.probe;

import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class ChecklistStore {
    private final AtomicFile current;

    ChecklistStore(File file) { current = new AtomicFile(file); }

    ChecklistSession load(ChecklistCatalog catalog) throws IOException, JSONException {
        byte[] bytes;
        try {
            bytes = current.readFully();
        } catch (FileNotFoundException absent) {
            if (current.getBaseFile().exists()) throw absent;
            return null;
        }
        JSONObject data = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        return ChecklistSession.decode(catalog, data.getJSONObject("session"), data.getBoolean("exported"));
    }

    void save(ChecklistSession session) throws IOException, JSONException {
        byte[] bytes = new JSONObject().put("session", session.encode()).put("exported", session.exported)
            .toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream output = current.startWrite();
        try {
            output.write(bytes);
            output.getFD().sync();
            current.finishWrite(output);
        } catch (IOException | RuntimeException failure) {
            current.failWrite(output);
            throw failure;
        }
    }
}
