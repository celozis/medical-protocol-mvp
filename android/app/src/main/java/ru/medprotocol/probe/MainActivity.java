package ru.medprotocol.probe;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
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
    private enum Step { HOME, AUDIO, TEXT }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ScreenUi ui;
    private LinearLayout header, home, audio, review, footer;
    private TextView status, sourceLabel, transcript, measurements, toolsStatus, reviewWarning, reviewStatus;
    private EditText checkedText;
    private Button record, stop, choose, run, save, qwen, draft, resumeText, modelChoice;
    private Button audioBack, reviewBack;
    private ProgressBar spinner;
    private File source;
    private JSONObject result;
    private volatile boolean recording, busy;
    private boolean preloadForReview, resumed;
    private MicrophoneRecording microphone;
    private Step step = Step.HOME;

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
        choose.setVisibility(idle ? View.VISIBLE : View.GONE);
        record.setVisibility(idle ? View.VISIBLE : View.GONE);
        run.setVisibility(step == Step.AUDIO && idle && source != null ? View.VISIBLE : View.GONE);
        stop.setVisibility(step == Step.AUDIO && recording ? View.VISIBLE : View.GONE);
        draft.setVisibility(step == Step.TEXT && canReview ? View.VISIBLE : View.GONE);
        footer.setVisibility(run.getVisibility() == View.VISIBLE || stop.getVisibility() == View.VISIBLE
            || draft.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
        save.setVisibility(canReview ? View.VISIBLE : View.GONE);
        measurements.setVisibility(canReview ? View.VISIBLE : View.GONE);
        resumeText.setVisibility(canReview ? View.VISIBLE : View.GONE);
        sourceLabel.setVisibility(source != null || recording ? View.VISIBLE : View.GONE);
        qwen.setEnabled(idle);
        audioBack.setEnabled(idle);
        reviewBack.setEnabled(idle);
        if (modelChoice != null) modelChoice.setEnabled(canReview);
        checkedText.setEnabled(canReview);
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void show(Step next) {
        step = next;
        home.setVisibility(next == Step.HOME ? View.VISIBLE : View.GONE);
        audio.setVisibility(next == Step.AUDIO ? View.VISIBLE : View.GONE);
        review.setVisibility(next == Step.TEXT ? View.VISIBLE : View.GONE);
        int title = switch (next) {
            case HOME -> R.string.inspection_title;
            case AUDIO -> R.string.main_audio;
            case TEXT -> R.string.main_review;
        };
        ui.audioHeader(header, title, next.ordinal());
        controls();
        ui.scrollToTop();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ScreenUi(this);
        header = ui.column();
        footer = ui.column();
        LinearLayout page = ui.guidedPage(header, footer);
        home = ui.column();
        ui.add(page, home, 0);
        ui.divider(home);
        ui.choice(home, R.string.audio_workflow, R.string.home_audio_description, () -> show(Step.AUDIO));
        ui.divider(home);
        ui.choice(home, R.string.checklist_open, R.string.home_checklist_description,
            () -> startActivity(new Intent(this, ChecklistActivity.class)));
        ui.divider(home);
        Button openSession = ui.button(home, getString(R.string.audio_open_saved), R.drawable.ui_folder, QUIET, 16);
        openSession.setOnClickListener(v -> startActivity(new Intent(this, DraftActivity.class)));

        audio = ui.column();
        ui.add(page, audio, 0);
        audioBack = ui.button(audio, getString(R.string.audio_home), R.drawable.ui_back, QUIET, 0);
        audioBack.setOnClickListener(v -> show(Step.HOME));
        ui.heading(audio, getString(R.string.audio_add_dialog), 21, 12);
        ui.text(audio, getString(R.string.main_audio_format), 15, false, R.color.ui_muted, 4);
        sourceLabel = ui.text(audio, getString(R.string.main_audio_empty), 16, true, R.color.ui_primary, 12);
        ui.badge(sourceLabel, R.drawable.ui_sound, R.color.ui_primary, R.color.ui_soft);
        spinner = ui.progress(audio, true, 8);
        status = ui.text(audio, "", 15, false, R.color.ui_muted, 8);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        record = ui.button(audio, getString(R.string.main_record), R.drawable.ui_microphone, SECONDARY, 12);
        choose = ui.button(audio, getString(R.string.main_choose), R.drawable.ui_folder, SECONDARY, 8);
        resumeText = ui.button(audio, getString(R.string.main_resume_text), 0, QUIET, 8);

        review = ui.column();
        ui.add(page, review, 0);
        reviewBack = ui.button(review, getString(R.string.audio_to_source), R.drawable.ui_back, QUIET, 0);
        reviewBack.setOnClickListener(v -> show(Step.AUDIO));
        reviewWarning = ui.text(review, getString(R.string.main_result_punctuation_error), 15, false, R.color.ui_warning, 8);
        ui.badge(reviewWarning, 0, R.color.ui_warning, R.color.ui_warning_surface);
        reviewWarning.setVisibility(View.GONE);
        TextView checkedLabel = ui.heading(review, getString(R.string.draft_verified_text), 16, 16);
        ui.text(review, getString(R.string.main_review_hint), 15, false, R.color.ui_muted, 4);
        checkedText = ui.editor(7);
        checkedText.setMaxLines(10);
        checkedText.setHint(R.string.main_review_edit_hint);
        checkedText.setId(View.generateViewId());
        checkedLabel.setLabelFor(checkedText.getId());
        ui.add(review, checkedText, 8);
        LinearLayout raw = ui.column();
        transcript = ui.text(raw, "", 16, false, R.color.ui_ink, 8);
        transcript.setTextIsSelectable(true);
        disclosure(review, R.string.draft_raw_text, raw, 12);
        reviewStatus = ui.text(review, "", 15, false, R.color.ui_warning, 8);
        reviewStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        reviewStatus.setVisibility(View.GONE);
        if (TrialModels.enabled(this)) {
            modelChoice = ui.button(review, TrialModels.choiceLabel(this), R.drawable.ui_tools, SECONDARY, 12);
            modelChoice.setOnClickListener(view -> TrialModels.choose(this, id -> {
                modelChoice.setText(TrialModels.choiceLabel(this));
                preloadForReview = true;
                prepareForReview();
            }));
        }
        LinearLayout tools = ui.column();
        qwen = ui.button(tools, getString(R.string.qwen_open), R.drawable.ui_tools, QUIET, 8);
        save = ui.button(tools, getString(R.string.main_save_result), R.drawable.ui_save, SECONDARY, 8);
        toolsStatus = ui.text(tools, "", 15, false, R.color.ui_muted, 8);
        toolsStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        toolsStatus.setVisibility(View.GONE);
        measurements = ui.text(tools, "", 14, false, R.color.ui_muted, 8);
        disclosure(audio, R.string.main_tools, tools, 12);
        footer.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(8));
        ui.divider(footer);
        run = ui.button(footer, getString(R.string.main_recognize), R.drawable.ui_arrow, PRIMARY, 8);
        stop = ui.button(footer, getString(R.string.main_stop), R.drawable.ui_stop, PRIMARY, 8);
        stop.setOnClickListener(v -> stopRecording());
        draft = ui.button(footer, getString(R.string.draft_generate), R.drawable.ui_arrow, PRIMARY, 8);
        File previous = new File(getFilesDir(), "last-result.json");
        if (previous.isFile()) {
            try {
                showResult(new JSONObject(new String(Files.readAllBytes(previous.toPath()), StandardCharsets.UTF_8)));
                message(getString(R.string.main_result_restored));
            }
            catch (Exception e) {
                android.util.Log.w("GigaAmProbe", "Previous transcript could not be opened", e);
                message(getString(R.string.audio_restore_failed));
            }
        }
        choose.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, 10);
        });
        record.setOnClickListener(v -> {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 20);
            else startRecording();
        });
        run.setOnClickListener(v -> requestRecognition());
        resumeText.setOnClickListener(v -> show(Step.TEXT));
        qwen.setOnClickListener(v -> startActivity(new Intent(this, QwenActivity.class)
            .putExtra(QwenActivity.VERIFIED_TEXT, checkedText.getText().toString())));
        draft.setOnClickListener(v -> openDraft());
        save.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, "gigaam-android-result.json"); startActivityForResult(intent, 11);
        });
        Step restored = state == null ? Step.HOME : Step.valueOf(state.getString("audio_step", Step.HOME.name()));
        if (state != null) {
            String savedSource = state.getString("audio_source");
            if (savedSource != null) {
                File restoredSource = new File(getFilesDir(), savedSource);
                if (restoredSource.isFile()) {
                    source = restoredSource;
                    sourceLabel.setText(state.getString("audio_label"));
                }
            }
        }
        show(restored == Step.TEXT && result == null ? Step.AUDIO : restored);
        boolean debug = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        if (debug && getIntent().getBooleanExtra(QwenActivity.RUN_CONTROL, false)) {
            startActivity(new Intent(this, QwenActivity.class).putExtra(QwenActivity.RUN_CONTROL, true));
        } else if (debug && getIntent().getBooleanExtra("run_control", false)) {
            // Control files are supplied into the debug application's private directory via adb run-as.
            show(Step.AUDIO);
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
            android.util.Log.e("GigaAmProbe", "Could not open draft", failure);
            reviewStatus.setText(R.string.audio_draft_open_failed);
            reviewStatus.setVisibility(View.VISIBLE);
            ui.scrollTo(reviewStatus);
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
        reviewStatus.setVisibility(View.GONE);
        toolsStatus.setVisibility(View.GONE);
        message("");
    }

    private void requestRecognition() {
        if (busy || recording || source == null) return;
        if (result == null) {
            recognize();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.audio_replace_title).setMessage(R.string.audio_replace_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.main_recognize, (dialog, button) -> recognize()).show();
    }

    private void recognize() {
        if (busy || recording || source == null) return;
        busy = true;
        preloadForReview = false;
        message(getString(R.string.audio_recognizing));
        controls();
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
                    show(Step.TEXT);
                });
            } catch (Throwable e) { error(e, R.string.audio_recognize_failed); }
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
    private void error(Throwable error, int guidance) {
        android.util.Log.e("GigaAmProbe", "Operation failed", error);
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            message(getString(guidance));
            done();
        });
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
                } catch (Throwable e) {
                    deleteIncompleteImport(imported);
                    error(e, R.string.audio_import_failed);
                    return;
                }
                try {
                    WaveAudio.read(imported);
                    File audio = new File(getFilesDir(), "import.wav");
                    Files.move(imported.toPath(), audio.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        source = audio;
                        sourceLabel.setText(R.string.main_imported_audio);
                        message("");
                        done();
                    });
                } catch (Throwable e) {
                    deleteIncompleteImport(imported);
                    error(e, R.string.audio_import_failed);
                }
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

    private void deleteIncompleteImport(File file) {
        if (file.exists() && !file.delete())
            android.util.Log.w("GigaAmProbe", "Could not remove incomplete WAV");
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
            microphone = MicrophoneRecording.start(this);
            recording = true;
            controls();
            sourceLabel.setText(getString(R.string.main_recording_timer, 0, 0));
            message("Идёт запись. Держите приложение открытым.");
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            MicrophoneRecording current = microphone;
            worker.execute(() -> {
                try {
                    File audio = new File(getFilesDir(), "recording.wav");
                    current.capture(audio, seconds -> runOnUiThread(() -> {
                        if (recording) sourceLabel.setText(getString(R.string.main_recording_timer,
                            seconds / 60, seconds % 60));
                    }));
                    runOnUiThread(() -> { source = audio; sourceLabel.setText(R.string.main_microphone_audio); message(""); });
                } catch (Throwable e) {
                    runOnUiThread(() -> sourceLabel.setText(source == null
                        ? R.string.main_audio_empty : R.string.main_previous_audio));
                    error(e, R.string.audio_record_failed);
                }
                finally {
                    runOnUiThread(() -> {
                        recording = false;
                        microphone = null;
                        done();
                    });
                }
            });
        } catch (Throwable e) {
            recording = false; error(e, R.string.audio_record_failed);
        }
    }
    private void stopRecording() {
        if (!recording || microphone == null) return;
        microphone.stop();
        recording = false; busy = true; controls(); message("Сохранение записи…");
    }

    @Override public void onBackPressed() {
        if (recording) stopRecording();
        else if (busy) Toast.makeText(this, R.string.qwen_wait, Toast.LENGTH_SHORT).show();
        else if (step == Step.TEXT) show(Step.AUDIO);
        else if (step == Step.AUDIO) show(Step.HOME);
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("audio_step", step.name());
        if (source != null) {
            state.putString("audio_source", source.getName());
            state.putString("audio_label", sourceLabel.getText().toString());
        }
        super.onSaveInstanceState(state);
    }
    @Override protected void onPause() {
        resumed = false;
        if (recording) stopRecording();
        if (!busy && result != null) {
            try { result.put("text", checkedText.getText().toString()); persist(result); }
            catch (Exception e) { android.util.Log.e("GigaAmProbe", "Save failed", e); }
        }
        super.onPause();
    }
    @Override protected void onDestroy() {
        if (microphone != null) microphone.stop();
        recording = false; worker.shutdownNow(); super.onDestroy();
    }
}
