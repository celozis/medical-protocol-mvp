package ru.medprotocol.probe;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static ru.medprotocol.probe.ScreenUi.Action.*;

public final class QwenActivity extends Activity {
    static final String VERIFIED_TEXT = "verified_text";
    static final String RUN_CONTROL = "run_qwen_control";
    static final String IMPORT_MODEL = "import_model";
    private static final int SELECT_GGUF = 30;
    private static final int MAX_TEXT_LENGTH = 2200;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ScreenUi ui;
    private QwenModel model;
    private Button choose, example, run, modelChoice;
    private EditText input;
    private TextView status, result;
    private LinearLayout output;
    private ProgressBar spinner;
    private boolean busy;
    private String pendingImport;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        DraftModelRuntime.clear(this);
        if (state != null) pendingImport = state.getString(IMPORT_MODEL);
        ui = new ScreenUi(this);
        LinearLayout page = ui.page();
        ui.back(page, this::onBackPressed);
        ui.heading(page, getString(R.string.qwen_title), 34, 12);
        ui.text(page, getString(R.string.qwen_intro), 16, false, R.color.ui_muted, 4);

        LinearLayout modelCard = ui.card(page, 20);
        ui.heading(modelCard, getString(R.string.qwen_model_title), 20, 0);
        if (TrialModels.enabled(this)) {
            modelChoice = ui.button(modelCard, TrialModels.choiceLabel(this), R.drawable.ui_tools, SECONDARY, 8);
            modelChoice.setOnClickListener(view -> TrialModels.choose(this, id -> {
                modelChoice.setText(TrialModels.choiceLabel(this));
                showMarkup(null);
                selectModel(id);
            }));
        }
        status = ui.text(modelCard, "", 16, false, R.color.ui_muted, 4);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        choose = ui.button(modelCard, getString(R.string.qwen_import), R.drawable.ui_folder, SECONDARY, 12);
        spinner = ui.progress(modelCard, true, 8);

        LinearLayout editor = ui.card(page, 16);
        TextView inputLabel = ui.heading(editor, getString(R.string.qwen_input_label), 20, 0);
        input = ui.editor(4);
        input.setId(View.generateViewId());
        inputLabel.setLabelFor(input.getId());
        input.setHint(R.string.main_review_edit_hint);
        String initial = state == null ? getIntent().getStringExtra(VERIFIED_TEXT) : state.getString(VERIFIED_TEXT);
        if (initial != null) input.setText(initial);
        ui.add(editor, input, 8);
        example = ui.button(editor, getString(R.string.qwen_example_button), R.drawable.ui_edit, QUIET, 8);
        run = ui.button(editor, getString(R.string.qwen_run), R.drawable.ui_arrow, PRIMARY, 12);
        output = ui.card(page, 16);
        ui.heading(output, getString(R.string.qwen_result), 20, 0);
        result = ui.text(output, "", 15, false, R.color.ui_ink, 8);
        result.setTextIsSelectable(true);
        showMarkup(null);

        selectModel(TrialModels.selected(this));
        choose.setOnClickListener(view -> chooseWeights());
        example.setOnClickListener(view -> input.setText(R.string.qwen_example));
        run.setOnClickListener(view -> runLabeling());
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                showMarkup(null);
                if (model != null && !busy) showModelState();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        controls();
        if (state == null && getIntent().getBooleanExtra(RUN_CONTROL, false)) {
            input.setText(R.string.qwen_example);
            runLabeling();
        } else if (state == null && getIntent().getBooleanExtra(IMPORT_MODEL, false)) {
            chooseWeights();
        }
    }

    private void selectModel(String id) {
        try {
            model = new QwenModel(this, id);
            showModelState();
            controls();
        } catch (Exception error) {
            model = null;
            failure(error);
        }
    }

    private void chooseWeights() {
        if (busy || model == null) return;
        pendingImport = model.id();
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(picker, SELECT_GGUF);
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request != SELECT_GGUF) return;
        String importId = pendingImport;
        pendingImport = null;
        if (code != RESULT_OK || data == null || busy || importId == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        setBusy(true);
        status.setText(R.string.qwen_check_weights);
        worker.execute(() -> {
            try (InputStream stream = getContentResolver().openInputStream(uri)) {
                ModelExecution.run(() -> {
                    DraftModelRuntime.discardIdle(this);
                    new QwenModel(this, importId).importWeights(stream,
                        percent -> post(() -> status.setText(getString(R.string.qwen_check_progress, percent))));
                    return null;
                });
                post(() -> { selectModel(TrialModels.selected(this)); setBusy(false); });
            } catch (Exception error) {
                post(() -> failure(error));
            }
        });
    }

    private void runLabeling() {
        if (busy || model == null || !model.isReady()) return;
        String text = input.getText().toString();
        if (text.trim().isEmpty() || text.length() > MAX_TEXT_LENGTH) {
            input.setError(getString(R.string.qwen_enter_short_text));
            return;
        }
        setBusy(true);
        showMarkup(null);
        status.setText(R.string.qwen_preparing);
        ui.scrollTo(status);
        worker.execute(() -> {
            try {
                long start = SystemClock.elapsedRealtime();
                JSONObject report = ModelExecution.run(() -> {
                    DraftModelRuntime.discardIdle(this);
                    return model.label(text, stage -> post(() -> status.setText(stage)));
                });
                report.put("total_ms", SystemClock.elapsedRealtime() - start);
                File pending = new File(getFilesDir(), "qwen-last-result.json.part");
                File saved = new File(getFilesDir(), "qwen-last-result.json");
                Files.write(pending.toPath(), report.toString(2).getBytes(StandardCharsets.UTF_8));
                Files.move(pending.toPath(), saved.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                String markup = report.getJSONObject("markup").toString(2);
                String timing = getString(R.string.qwen_timings, report.getLong("load_ms") / 1000.0,
                    report.getLong("first_token_after_load_ms") / 1000.0, report.getLong("generation_ms") / 1000.0,
                    report.getInt("output_tokens"));
                post(() -> {
                    showMarkup(markup);
                    status.setText(timing);
                    setBusy(false);
                    ui.scrollTo(output);
                });
            } catch (Exception | LinkageError error) {
                post(() -> failure(error));
            }
        });
    }

    private void post(Runnable action) {
        runOnUiThread(() -> { if (!isDestroyed()) action.run(); });
    }

    private void showModelState() {
        status.setText(model.isReady() ? getString(R.string.qwen_model_ready)
            : getString(R.string.qwen_select_model, model.filename()));
    }

    private void showMarkup(String markup) {
        result.setText(markup);
        output.setVisibility(markup == null ? View.GONE : View.VISIBLE);
    }

    private void controls() {
        choose.setEnabled(!busy && model != null);
        if (modelChoice != null) modelChoice.setEnabled(!busy);
        run.setEnabled(!busy && model != null && model.isReady());
        input.setEnabled(!busy);
        example.setEnabled(!busy);
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void setBusy(boolean value) {
        busy = value;
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        controls();
    }

    private void failure(Throwable error) {
        status.setText(getString(R.string.qwen_error, error.getMessage()));
        setBusy(false);
    }

    @Override public void onBackPressed() {
        if (busy) Toast.makeText(this, R.string.qwen_wait, Toast.LENGTH_SHORT).show();
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(VERIFIED_TEXT, input.getText().toString());
        state.putString(IMPORT_MODEL, pendingImport);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

}
