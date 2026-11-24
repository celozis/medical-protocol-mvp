package ru.medprotocol.probe;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.*;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status, sourceLabel, transcript;
    private EditText checkedText;
    private Button record, choose, run, save, qwen, draft;
    private ProgressBar spinner;
    private File source;
    private JSONObject result;
    private volatile boolean recording, busy;
    private AudioRecord microphone;
    private long reviewStarted;

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(LinearLayout parent, String value, int size) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size);
        view.setTextColor(Color.rgb(19, 78, 74)); view.setPadding(0, dp(8), 0, dp(8)); parent.addView(view); return view;
    }
    private Button button(LinearLayout parent, String value) {
        Button view = new Button(this); view.setText(value); view.setAllCaps(false); view.setMinHeight(dp(48));
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2)); return view;
    }
    private void message(String value) { runOnUiThread(() -> status.setText(value)); }
    private void controls() {
        choose.setEnabled(!busy && !recording); run.setEnabled(!busy && !recording && source != null);
        record.setEnabled(!busy || recording); record.setText(recording ? "Остановить запись" : "Записать учебный диалог");
        save.setEnabled(!busy && !recording && result != null);
        qwen.setEnabled(!busy && !recording);
        draft.setEnabled(!busy && !recording && result != null);
        checkedText.setEnabled(!busy && !recording && result != null);
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
    }
    private void clearResult() { result = null; transcript.setText(""); checkedText.setText(""); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(16), dp(24), dp(32)); page.setBackgroundColor(Color.rgb(240, 253, 250)); scroll.addView(page);
        label(page, getString(R.string.inspection_title), 26);
        label(page, "Локальное распознавание на Android\nGigaAM v3 CTC int8 · CPU · 4 потока", 16);
        label(page, "Используйте вымышленный учебный диалог. Запись до 120 секунд; во время записи держите приложение открытым.", 16);
        choose = button(page, "Выбрать WAV · 16 кГц · моно");
        record = button(page, "Записать учебный диалог");
        sourceLabel = label(page, "Аудио ещё не выбрано", 16);
        run = button(page, "Распознать на телефоне");
        spinner = new ProgressBar(this); page.addView(spinner);
        status = label(page, "Модель входит в APK. Интернет для обработки не нужен.", 16);
        qwen = button(page, getString(R.string.qwen_open));
        label(page, "Исходная расшифровка", 20);
        transcript = label(page, "", 16); transcript.setTextIsSelectable(true);
        TextView checkedLabel = label(page, "Проверенный текст", 20);
        checkedText = new EditText(this); checkedText.setTextSize(16); checkedText.setMinLines(4);
        checkedText.setGravity(android.view.Gravity.TOP); checkedText.setHint("Здесь можно исправить расшифровку");
        checkedText.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        checkedLabel.setLabelFor(View.generateViewId()); checkedText.setId(checkedLabel.getLabelFor()); page.addView(checkedText);
        draft = button(page, getString(R.string.draft_generate));
        save = button(page, "Сохранить результат и замеры JSON");
        setContentView(scroll);
        File previous = new File(getFilesDir(), "last-result.json");
        if (previous.isFile()) {
            try { showResult(new JSONObject(new String(Files.readAllBytes(previous.toPath()), StandardCharsets.UTF_8))); }
            catch (Exception e) { status.setText("Предыдущий результат не прочитан: " + e.getMessage()); }
        }
        choose.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, 10);
        });
        record.setOnClickListener(v -> {
            if (recording) { stopRecording(); return; }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 20);
            else startRecording();
        });
        run.setOnClickListener(v -> recognize());
        qwen.setOnClickListener(v -> startActivity(new Intent(this, QwenActivity.class)
            .putExtra(QwenActivity.VERIFIED_TEXT, checkedText.getText().toString())));
        draft.setOnClickListener(v -> openDraft());
        save.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, "gigaam-android-result.json"); startActivityForResult(intent, 11);
        });
        controls();
        boolean debug = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        if (debug && getIntent().getBooleanExtra(QwenActivity.RUN_CONTROL, false)) {
            startActivity(new Intent(this, QwenActivity.class).putExtra(QwenActivity.RUN_CONTROL, true));
        } else if (debug && getIntent().getBooleanExtra("run_control", false)) {
            // Control files are supplied into the debug application's private directory via adb run-as.
            source = new File(getFilesDir(), "control.wav"); sourceLabel.setText("Контрольный WAV");
            if (source.isFile()) recognize(); else message("Контрольный файл ещё не передан.");
        }
    }

    private void openDraft() {
        if (busy || recording || result == null) return;
        String verifiedText = checkedText.getText().toString();
        if (verifiedText.trim().isEmpty()) {
            checkedText.setError(getString(R.string.draft_empty_text));
            return;
        }
        try {
            JSONObject snapshot = new JSONObject(result.toString()).put("text", verifiedText);
            startActivity(new Intent(this, DraftActivity.class)
                .putExtra(DraftActivity.RECOGNITION, snapshot.toString())
                .putExtra(DraftActivity.REVIEW_MS, SystemClock.elapsedRealtime() - reviewStarted));
        } catch (org.json.JSONException failure) {
            error(failure);
        }
    }

    private void showResult(JSONObject value) {
        result = value;
        reviewStarted = SystemClock.elapsedRealtime();
        transcript.setText(value.optString("transcript")); checkedText.setText(value.optString("text"));
        status.setText(String.format(Locale.ROOT,
            "Готово. Аудио: %.1f с\nЗагрузка модели: %.2f с\nРаспознавание: %.2f с · RTF %.3f\nОбщее время: %.2f с",
            value.optDouble("audio_seconds"), value.optDouble("load_seconds"), value.optDouble("asr_seconds"), value.optDouble("rtf"), value.optDouble("total_seconds")));
    }
    private void recognize() {
        if (busy || recording || source == null) return;
        busy = true; clearResult(); controls();
        File input = source;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(() -> {
            try {
                JSONObject value = ModelExecution.run(() -> GigaAm.recognize(this, input, this::message));
                persist(value);
                runOnUiThread(() -> { showResult(value); done(); });
            } catch (Throwable e) { error(e); }
        });
    }
    private void persist(JSONObject value) throws Exception {
        File temp = new File(getFilesDir(), "last-result.json.part");
        Files.write(temp.toPath(), value.toString(2).getBytes(StandardCharsets.UTF_8));
        Files.move(temp.toPath(), new File(getFilesDir(), "last-result.json").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    private void done() {
        busy = false; getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); controls();
    }
    private void error(Throwable error) {
        android.util.Log.e("GigaAmProbe", "Operation failed", error);
        runOnUiThread(() -> { message("Ошибка: " + error.getClass().getSimpleName() + "\n" + error.getMessage()); done(); });
    }

    @Override public void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == 10) {
            busy = true; controls(); message("Чтение WAV…");
            worker.execute(() -> {
                File imported = new File(getFilesDir(), "import.wav.part");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(imported))) {
                    if (in == null) throw new IOException("Нет доступа к файлу");
                    byte[] buffer = new byte[65536]; int n, count = 0;
                    while ((n = in.read(buffer)) != -1) {
                        count += n;
                        if (count > 8 * 1024 * 1024) throw new IOException("Для проверки нужен WAV до 120 секунд.");
                        out.write(buffer, 0, n);
                    }
                } catch (Throwable e) { error(e); return; }
                try {
                    WaveAudio.read(imported);
                    File audio = new File(getFilesDir(), "import.wav");
                    Files.move(imported.toPath(), audio.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    runOnUiThread(() -> { source = audio; clearResult(); sourceLabel.setText("Выбран WAV из файлов"); status.setText("Можно запускать распознавание."); done(); });
                } catch (Throwable e) { error(e); }
            });
        } else if (request == 11 && result != null) {
            try {
                result.put("text", checkedText.getText().toString()); persist(result);
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("Нет доступа к сохранению");
                    out.write(result.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                status.setText("JSON сохранён. Исходная расшифровка и проверенный текст хранятся отдельно.");
            } catch (Throwable e) { error(e); }
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 20 && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) startRecording();
        else message("Разрешение на микрофон не предоставлено. Можно выбрать готовый WAV.");
    }
    private void startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            message("Для записи нужно разрешение на микрофон."); return;
        }
        try {
            int minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IOException("Микрофон не поддерживает 16 кГц.");
            microphone = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, 8192));
            if (microphone.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Не удалось открыть микрофон.");
            microphone.startRecording(); recording = true; clearResult(); controls();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            AudioRecord current = microphone;
            worker.execute(() -> {
                short[] pcm = new short[WaveAudio.MAX_SAMPLES]; int count = 0;
                try {
                    while (recording && count < pcm.length) {
                        int n = current.read(pcm, count, Math.min(1600, pcm.length - count));
                        if (n < 0) { if (recording) throw new IOException("Ошибка микрофона " + n); else break; }
                        count += n;
                        message(String.format(Locale.ROOT, "Запись %.1f с / 120 с. Нажмите «Остановить запись».", count / 16000.));
                    }
                    if (count < 320) throw new IOException("Запись слишком короткая.");
                    File audio = new File(getFilesDir(), "recording.wav"); WaveAudio.write(audio, pcm, count);
                    runOnUiThread(() -> { source = audio; sourceLabel.setText("Учебная запись с микрофона"); status.setText("Запись сохранена. Можно распознать."); });
                } catch (Throwable e) { error(e); }
                finally {
                    recording = false;
                    try { current.stop(); } catch (Exception ignored) { }
                    current.release(); microphone = null;
                    runOnUiThread(this::done);
                }
            });
        } catch (Throwable e) {
            if (microphone != null) { microphone.release(); microphone = null; }
            recording = false; error(e);
        }
    }
    private void stopRecording() {
        recording = false; busy = true; controls(); message("Сохранение записи…");
    }
    @Override protected void onPause() {
        if (recording) stopRecording();
        if (result != null) {
            try { result.put("text", checkedText.getText().toString()); persist(result); }
            catch (Exception e) { android.util.Log.e("GigaAmProbe", "Save failed", e); }
        }
        super.onPause();
    }
    @Override protected void onDestroy() {
        recording = false; worker.shutdownNow(); super.onDestroy();
    }
}
