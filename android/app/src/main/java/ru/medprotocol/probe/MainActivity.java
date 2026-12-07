package ru.medprotocol.probe;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

import static ru.medprotocol.probe.ScreenUi.Action.*;

public final class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ScreenUi ui;
    private LinearLayout review;
    private TextView status, sourceLabel, transcript, measurements, toolsStatus, sourceFormat, reviewWarning;
    private EditText checkedText;
    private Button record, choose, run, save, qwen, draft, openSession, resumeText, modelChoice;
    private ProgressBar spinner;
    private File source;
    private JSONObject result;
    private volatile boolean recording, busy;
    private boolean preloadForReview, resumed;
    private AudioRecord microphone;

    private void message(String value) {
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            status.setText(value);
            status.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }
    private void controls() {
        boolean idle = !busy && !recording;
        boolean canReview = idle && result != null;
        choose.setEnabled(idle);
        run.setVisibility(source != null && !recording ? View.VISIBLE : View.GONE);
        run.setEnabled(idle && source != null);
        ui.styleButton(run, R.drawable.ui_arrow, result == null ? PRIMARY : SECONDARY);
        record.setEnabled(!busy || recording);
        record.setText(recording ? R.string.main_stop : R.string.main_record);
        ui.styleButton(record, recording ? R.drawable.ui_stop : R.drawable.ui_microphone,
            recording ? DANGER : source == null && result == null ? PRIMARY : SECONDARY);
        save.setVisibility(canReview ? View.VISIBLE : View.GONE);
        measurements.setVisibility(canReview ? View.VISIBLE : View.GONE);
        sourceFormat.setText(R.string.main_audio_format);
        resumeText.setVisibility(canReview ? View.VISIBLE : View.GONE);
        review.setVisibility(result == null ? View.GONE : View.VISIBLE);
        qwen.setEnabled(idle);
        openSession.setEnabled(idle);
        draft.setEnabled(canReview);
        if (modelChoice != null) modelChoice.setEnabled(canReview);
        checkedText.setEnabled(canReview);
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
    }
    private void clearResult() {
        preloadForReview = false;
        DraftModelRuntime.clear(this);
        result = null;
        transcript.setText("");
        checkedText.setText("");
        toolsStatus.setVisibility(View.GONE);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ScreenUi(this);
        LinearLayout page = ui.page();
        ui.brand(page, getString(R.string.app_name));
        ui.heading(page, getString(R.string.inspection_title), 34, 24);
        ui.text(page, getString(R.string.main_intro), 16, false, R.color.ui_muted, 4);

        LinearLayout audio = ui.card(page, 20);
        ui.heading(audio, getString(R.string.main_audio), 22, 0);
        sourceLabel = ui.text(audio, getString(R.string.main_audio_empty), 16, true, R.color.ui_primary, 12);
        ui.badge(sourceLabel, R.drawable.ui_sound, R.color.ui_primary, R.color.ui_soft);
        sourceFormat = ui.text(audio, "", 14, false, R.color.ui_muted, 8);
        spinner = ui.progress(audio, true, 8);
        status = ui.text(audio, "", 15, false, R.color.ui_muted, 8);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        resumeText = ui.button(audio, getString(R.string.main_resume_text), R.drawable.ui_arrow, PRIMARY, 16);
        run = ui.button(audio, getString(R.string.main_recognize), R.drawable.ui_arrow, PRIMARY, 12);
        record = ui.button(audio, getString(R.string.main_record), R.drawable.ui_microphone, PRIMARY, 12);
        choose = ui.button(audio, getString(R.string.main_choose), R.drawable.ui_folder, SECONDARY, 8);

        review = ui.card(page, 16);
        ui.heading(review, getString(R.string.main_review), 22, 0);
        ui.text(review, getString(R.string.main_review_hint), 16, false, R.color.ui_muted, 4);
        reviewWarning = ui.text(review, getString(R.string.main_result_punctuation_error), 15, false, R.color.ui_warning, 8);
        ui.badge(reviewWarning, 0, R.color.ui_warning, R.color.ui_warning_surface);
        reviewWarning.setVisibility(View.GONE);
        TextView checkedLabel = ui.heading(review, getString(R.string.draft_verified_text), 16, 16);
        checkedText = ui.editor(4);
        checkedText.setHint(R.string.main_review_edit_hint);
        checkedText.setId(View.generateViewId());
        checkedLabel.setLabelFor(checkedText.getId());
        ui.add(review, checkedText, 8);
        LinearLayout raw = ui.column();
        transcript = ui.text(raw, "", 16, false, R.color.ui_ink, 8);
        transcript.setTextIsSelectable(true);
        disclosure(review, R.string.draft_raw_text, raw, 12);
        if (TrialModels.enabled(this)) {
            modelChoice = ui.button(review, TrialModels.choiceLabel(this), R.drawable.ui_tools, SECONDARY, 12);
            modelChoice.setOnClickListener(view -> TrialModels.choose(this, id -> {
                modelChoice.setText(TrialModels.choiceLabel(this));
                preloadForReview = true;
                prepareForReview();
            }));
        }
        draft = ui.button(review, getString(R.string.draft_generate), R.drawable.ui_arrow, PRIMARY, 16);

        openSession = ui.button(page, getString(R.string.session_open), R.drawable.ui_folder, SECONDARY, 16);
        TextView offline = ui.text(page, getString(R.string.main_offline), 14, true, R.color.ui_positive, 16);
        ui.badge(offline, R.drawable.ui_shield, R.color.ui_positive, R.color.ui_positive_surface);
        LinearLayout tools = ui.column();
        qwen = ui.button(tools, getString(R.string.qwen_open), R.drawable.ui_tools, QUIET, 8);
        save = ui.button(tools, getString(R.string.main_save_result), R.drawable.ui_save, SECONDARY, 8);
        toolsStatus = ui.text(tools, "", 15, false, R.color.ui_muted, 8);
        toolsStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        toolsStatus.setVisibility(View.GONE);
        measurements = ui.text(tools, "", 14, false, R.color.ui_muted, 8);
        disclosure(page, R.string.main_tools, tools, 12);
        File previous = new File(getFilesDir(), "last-result.json");
        if (previous.isFile()) {
            try {
                showResult(new JSONObject(new String(Files.readAllBytes(previous.toPath()), StandardCharsets.UTF_8)));
                message(getString(R.string.main_result_restored));
            }
            catch (Exception e) { message("Предыдущий результат не прочитан: " + e.getMessage()); }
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
        resumeText.setOnClickListener(v -> ui.scrollTo(review));
        openSession.setOnClickListener(v -> startActivity(new Intent(this, DraftActivity.class)));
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
            source = new File(getFilesDir(), "control.wav");
            sourceLabel.setText(R.string.main_control_audio);
            if (source.isFile()) recognize();
            else { source = null; message("Контрольный файл ещё не передан."); controls(); }
        }
    }

    private void disclosure(LinearLayout parent, int labelId, LinearLayout panel, int gap) {
        String label = getString(labelId);
        ui.disclosure(parent, label, getString(R.string.draft_hide_panel, label), panel, gap);
    }

    private void openDraft() {
        if (busy || recording || result == null) return;
        String verifiedText = checkedText.getText().toString();
        if (verifiedText.trim().isEmpty()) {
            checkedText.setError(getString(R.string.draft_empty_text));
            checkedText.requestFocus();
            return;
        }
        String modelId = TrialModels.selected(this);
        if (!TrialModels.canGenerate(this, modelId)) return;
        try {
            startActivity(DraftActivity.newDraft(this, result.getString("transcript"), verifiedText, modelId));
            preloadForReview = false;
        } catch (IOException | org.json.JSONException failure) {
            error(failure);
        }
    }

    private void showResult(JSONObject value) {
        result = value;
        transcript.setText(value.optString("transcript")); checkedText.setText(value.optString("text"));
        String timings = String.format(Locale.ROOT,
            "%s\nАудио: %.1f с\nЗагрузка модели: %.2f с\nРаспознавание: %.2f с · RTF %.3f\nОбщее время: %.2f с",
            getString(R.string.main_timings),
            value.optDouble("audio_seconds"), value.optDouble("load_seconds"), value.optDouble("asr_seconds"),
            value.optDouble("rtf"), value.optDouble("total_seconds"));
        measurements.setText(timings);
        reviewWarning.setVisibility("error".equals(value.optString("punctuation_status")) ? View.VISIBLE : View.GONE);
        message(getString(R.string.main_result_ready));
    }
    private void recognize() {
        if (busy || recording || source == null) return;
        busy = true; clearResult(); controls();
        File input = source;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(() -> {
            try {
                JSONObject value = ModelExecution.run(() -> {
                    DraftModelRuntime.discardIdle(this);
                    return GigaAm.recognize(this, input, this::message);
                });
                persist(value);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    showResult(value);
                    done();
                    preloadForReview = true;
                    prepareForReview();
                    ui.scrollTo(review);
                });
            } catch (Throwable e) { error(e); }
        });
    }
    private void prepareForReview() {
        if (modelChoice != null && resumed && preloadForReview && result != null && !busy && !recording) {
            DraftModelRuntime.prepare(this, TrialModels.selected(this));
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (modelChoice != null) {
            modelChoice.setText(TrialModels.choiceLabel(this));
            prepareForReview();
        }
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
                    runOnUiThread(() -> {
                        source = audio;
                        clearResult();
                        sourceLabel.setText(R.string.main_imported_audio);
                        message("");
                        done();
                    });
                } catch (Throwable e) { error(e); }
            });
        } else if (request == 11 && result != null) {
            try {
                result.put("text", checkedText.getText().toString()); persist(result);
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("Нет доступа к сохранению");
                    out.write(result.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                toolsStatus.setText(R.string.main_result_saved);
                toolsStatus.setVisibility(View.VISIBLE);
            } catch (Exception e) {
                toolsStatus.setText(R.string.main_result_save_failed);
                toolsStatus.setVisibility(View.VISIBLE);
                android.util.Log.e("GigaAmProbe", "Save failed", e);
            }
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
            sourceLabel.setText(getString(R.string.main_recording_timer, 0, 0));
            message("Идёт запись. Держите приложение открытым.");
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            AudioRecord current = microphone;
            worker.execute(() -> {
                short[] pcm = new short[WaveAudio.MAX_SAMPLES]; int count = 0;
                try {
                    while (recording && count < pcm.length) {
                        int n = current.read(pcm, count, Math.min(1600, pcm.length - count));
                        if (n < 0) { if (recording) throw new IOException("Ошибка микрофона " + n); else break; }
                        int previousSecond = count / 16000;
                        count += n;
                        if (count / 16000 != previousSecond && recording) {
                            int seconds = count / 16000;
                            runOnUiThread(() -> {
                                if (recording) sourceLabel.setText(getString(R.string.main_recording_timer,
                                    seconds / 60, seconds % 60));
                            });
                        }
                    }
                    if (count < 320) throw new IOException("Запись слишком короткая.");
                    File audio = new File(getFilesDir(), "recording.wav"); WaveAudio.write(audio, pcm, count);
                    runOnUiThread(() -> { source = audio; sourceLabel.setText(R.string.main_microphone_audio); message(""); });
                } catch (Throwable e) {
                    runOnUiThread(() -> sourceLabel.setText(source == null
                        ? R.string.main_audio_empty : R.string.main_previous_audio));
                    error(e);
                }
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
        resumed = false;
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
