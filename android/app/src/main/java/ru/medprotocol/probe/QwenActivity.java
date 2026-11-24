package ru.medprotocol.probe;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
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

public final class QwenActivity extends Activity {
    static final String VERIFIED_TEXT = "verified_text";
    static final String RUN_CONTROL = "run_qwen_control";
    private static final int SELECT_GGUF = 30;
    private static final int MAX_TEXT_LENGTH = 2200;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private QwenModel model;
    private Button choose, example, run;
    private EditText input;
    private TextView status, resultLabel, result;
    private ProgressBar spinner;
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(16), dp(24), dp(32));
        scroll.addView(content);

        TextView title = label(content, R.string.qwen_title, 26);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        choose = button(content, R.string.qwen_import);
        TextView inputLabel = label(content, R.string.qwen_input_label, 20);
        input = new EditText(this);
        input.setId(View.generateViewId());
        inputLabel.setLabelFor(input.getId());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setMinLines(4);
        input.setTextSize(16);
        String initial = state == null ? getIntent().getStringExtra(VERIFIED_TEXT) : state.getString(VERIFIED_TEXT);
        if (initial != null) input.setText(initial);
        content.addView(input, new LinearLayout.LayoutParams(-1, -2));
        example = button(content, R.string.qwen_example_button);
        run = button(content, R.string.qwen_run);
        spinner = new ProgressBar(this);
        content.addView(spinner, new LinearLayout.LayoutParams(-2, -2));
        status = label(content, 0, 16);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        resultLabel = label(content, R.string.qwen_result, 20);
        result = label(content, 0, 16);
        result.setTextIsSelectable(true);
        showMarkup(null);
        setContentView(scroll);

        try {
            model = new QwenModel(this);
            showModelState();
        } catch (Exception error) {
            failure(error);
        }
        choose.setOnClickListener(view -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(picker, SELECT_GGUF);
        });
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
        }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request != SELECT_GGUF || code != RESULT_OK || data == null || busy || model == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        setBusy(true);
        status.setText(R.string.qwen_check_weights);
        worker.execute(() -> {
            try (InputStream stream = getContentResolver().openInputStream(uri)) {
                model.importWeights(stream, percent -> post(() -> status.setText(getString(R.string.qwen_check_progress, percent))));
                post(() -> { showModelState(); setBusy(false); });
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
        worker.execute(() -> {
            try {
                long start = SystemClock.elapsedRealtime();
                JSONObject report = ModelExecution.run(() -> model.label(text, stage -> post(() -> status.setText(stage))));
                report.put("total_ms", SystemClock.elapsedRealtime() - start);
                File pending = new File(getFilesDir(), "qwen-last-result.json.part");
                File saved = new File(getFilesDir(), "qwen-last-result.json");
                Files.write(pending.toPath(), report.toString(2).getBytes(StandardCharsets.UTF_8));
                Files.move(pending.toPath(), saved.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                String markup = report.getJSONObject("markup").toString(2);
                String timing = getString(R.string.qwen_timings, report.getLong("load_ms") / 1000.0,
                    report.getLong("first_token_after_load_ms") / 1000.0, report.getLong("generation_ms") / 1000.0,
                    report.getInt("output_tokens"));
                post(() -> { showMarkup(markup); status.setText(timing); setBusy(false); });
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
        resultLabel.setVisibility(markup == null ? View.GONE : View.VISIBLE);
        result.setVisibility(resultLabel.getVisibility());
    }

    private void controls() {
        choose.setEnabled(!busy && model != null);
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
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private TextView label(LinearLayout content, int stringId, int size) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setPadding(0, dp(8), 0, dp(8));
        if (stringId != 0) view.setText(stringId);
        content.addView(view);
        return view;
    }

    private Button button(LinearLayout content, int label) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setMinHeight(dp(48));
        content.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }
}
