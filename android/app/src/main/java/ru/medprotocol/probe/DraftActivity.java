package ru.medprotocol.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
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

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DraftActivity extends Activity {
    private static final String SCREEN_ID = "draft_screen_id";
    private static final int OPEN_SESSION = 1;
    private static final int SAVE_SESSION = 2;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout draftContent;
    private TextView status, stale, rawText;
    private EditText checkedText;
    private Button generate, open, save;
    private ProgressBar spinner;
    private List<Button> fieldEdits = new ArrayList<>();
    private String transcript;
    private JSONObject report;
    private DraftScreenState recovery;
    private boolean busy;

    static Intent newDraft(Context context, String transcript, String checkedText) throws IOException, JSONException {
        DraftScreenState initial = new DraftScreenState(context, null);
        initial.write(transcript, checkedText, null);
        return new Intent(context, DraftActivity.class).putExtra(SCREEN_ID, initial.id);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String savedId = state == null ? getIntent().getStringExtra(SCREEN_ID) : state.getString(SCREEN_ID);
        recovery = new DraftScreenState(this, savedId);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = column();
        page.setPadding(dp(24), dp(16), dp(24), dp(32));
        page.setFocusableInTouchMode(true);
        scroll.addView(page);

        text(page, getString(R.string.draft_title), 26, true);
        status = text(page, "", 16, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        spinner = new ProgressBar(this);
        spinner.setVisibility(View.GONE);
        page.addView(spinner, new LinearLayout.LayoutParams(-2, -2));
        open = button(page, getString(R.string.session_open));
        open.setOnClickListener(view -> selectFile(OPEN_SESSION));
        save = button(page, getString(R.string.session_save));
        save.setOnClickListener(view -> selectFile(SAVE_SESSION));
        generate = button(page, getString(R.string.draft_generate));
        generate.setOnClickListener(view -> requestGeneration());
        stale = text(page, getString(R.string.draft_stale), 16, true);
        stale.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stale.setVisibility(View.GONE);
        addTranscripts(page);
        draftContent = column();
        page.addView(draftContent);
        setContentView(scroll);
        page.requestFocus();
        updateControls();

        try {
            if (savedId != null) {
                showSession(recovery.read());
                if (state == null) requestGeneration();
                else if (state.getBoolean("busy")) status.setText(R.string.draft_interrupted);
            } else {
                status.setText(R.string.session_choose);
                if (state == null) selectFile(OPEN_SESSION);
            }
        } catch (IOException | JSONException error) {
            status.setText(R.string.session_restore_failed);
        }
    }

    private void requestGeneration() {
        if (busy || transcript == null) return;
        String text = checkedText.getText().toString();
        if (text.trim().isEmpty()) {
            status.setText(R.string.draft_empty_text);
            return;
        }
        if (report == null) {
            generate(text);
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(R.string.draft_replace_title)
            .setMessage(R.string.draft_replace_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.draft_regenerate, (dialog, button) -> generate(text))
            .show();
    }

    private void generate(String text) {
        setBusy(true);
        status.setText(R.string.draft_prepare);
        worker.execute(() -> {
            try {
                JSONObject outcome = ProtocolCore.generateDraft(this, text,
                    message -> post(() -> status.setText(message)));
                post(() -> {
                    try {
                        showDraft(outcome);
                        status.setText(R.string.draft_generated);
                        setBusy(false);
                    } catch (JSONException error) {
                        generationFailed(error);
                    }
                });
            } catch (Exception | LinkageError error) {
                post(() -> generationFailed(error));
            }
        });
    }

    private void showDraft(JSONObject outcome) throws JSONException {
        LinearLayout panel = column();
        List<Button> edits = new ArrayList<>();
        if (outcome != null) {
            JSONObject draft = outcome.getJSONObject("draft");
            JSONObject review = outcome.getJSONObject("review");
            JSONObject values = draft.getJSONObject("fields");
            JSONObject statusLabels = outcome.getJSONObject("status_labels");
            JSONArray fields = outcome.getJSONArray("fields");
            text(panel, outcome.getString("title"), 18, false);
            text(panel, getString(R.string.draft_ready, review.getInt("filled"), fields.length()), 16, false);
            if (outcome.has("draft_ms")) {
                text(panel, getString(R.string.draft_duration, outcome.getLong("draft_ms") / 1000.0), 16, false);
            }
            showReview(panel, review, fields, values);

            text(panel, getString(R.string.draft_fields), 22, true);
            for (int i = 0; i < fields.length(); i++) {
                JSONObject field = fields.getJSONObject(i);
                edits.add(showField(panel, field, values.getJSONObject(field.getString("key")), statusLabels));
            }
        }
        draftContent.removeAllViews();
        draftContent.addView(panel);
        fieldEdits = edits;
        report = outcome;
        updateFreshness();
        updateControls();
    }

    private void showReview(LinearLayout panel, JSONObject review, JSONArray fields, JSONObject values) throws JSONException {
        LinearLayout followUps = column();
        int conflicts = 0;
        for (int i = 0; i < fields.length(); i++) {
            JSONObject field = fields.getJSONObject(i);
            JSONObject item = values.getJSONObject(field.getString("key"));
            if (item.getString("status").equals("review")) {
                if (conflicts++ == 0) text(followUps, getString(R.string.draft_review_conflicts), 18, true);
                text(followUps, field.getString("label"), 16, true);
                showEvidence(followUps, item.getJSONArray("evidence"));
            }
        }
        Set<String> represented = new HashSet<>();
        int count = conflicts;
        JSONArray questions = review.getJSONArray("questions");
        for (int i = 0; i < questions.length(); i++) {
            JSONObject question = questions.getJSONObject(i);
            String followUp = question.getString("follow_up");
            if (followUp.isEmpty()) continue;
            represented.add(question.getString("field_key") + "\n" + followUp);
            text(followUps, getString(R.string.draft_review_item, question.getString("status"), followUp), 16, false);
            showQuote(followUps, R.string.draft_question, question.getString("asked"));
            showQuote(followUps, R.string.draft_answer, question.getString("answer"));
            count++;
        }
        JSONArray notes = review.getJSONArray("follow_ups");
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.getJSONObject(i);
            String prompt = note.getString("text");
            if (represented.contains(note.getString("field_key") + "\n" + prompt)) continue;
            text(followUps, getString(R.string.draft_review_item, note.getString("recipient"), prompt), 16, false);
            count++;
        }
        if (count != 0) disclosure(panel, getString(R.string.draft_review, count), followUps);
    }

    private void addTranscripts(LinearLayout parent) {
        LinearLayout transcripts = column();
        text(transcripts, getString(R.string.draft_raw_text), 18, true);
        rawText = text(transcripts, "", 16, false);
        rawText.setTextIsSelectable(true);
        TextView checkedLabel = text(transcripts, getString(R.string.draft_verified_text), 18, true);
        checkedText = editor();
        checkedText.setId(View.generateViewId());
        checkedLabel.setLabelFor(checkedText.getId());
        checkedText.setSaveEnabled(false);
        checkedText.setMinLines(4);
        transcripts.addView(checkedText, new LinearLayout.LayoutParams(-1, -2));
        checkedText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateFreshness(); }
            @Override public void afterTextChanged(Editable value) { }
        });
        disclosure(parent, getString(R.string.draft_texts), transcripts);
    }

    private void showSession(JSONObject session) throws JSONException {
        String raw = session.getString("transcript");
        String text = session.getString("text");
        showDraft(session.isNull("report") ? null : session.getJSONObject("report"));
        transcript = raw;
        rawText.setText(raw);
        checkedText.setText(text);
        updateControls();
    }

    private void updateFreshness() {
        boolean current = report == null || report.optJSONObject("draft").optString("source_text")
            .contentEquals(checkedText.getText());
        stale.setVisibility(current ? View.GONE : View.VISIBLE);
    }

    private Button showField(LinearLayout panel, JSONObject field, JSONObject item, JSONObject statusLabels)
            throws JSONException {
        LinearLayout row = column();
        row.setPadding(0, dp(8), 0, dp(16));
        panel.addView(row);
        String label = field.getString("label");
        String key = field.getString("key");
        String unit = field.getString("unit");
        text(row, label, 18, true);
        String value = item.getString("value");
        if (!value.isEmpty()) {
            text(row, unit.isEmpty() ? value : getString(R.string.draft_value_with_unit, value, unit), 16, false);
        }
        String fieldStatus = item.optBoolean("manual_clear") ? getString(R.string.draft_manual_clear)
            : statusLabels.getString(item.getString("status"));
        text(row, fieldStatus, 16, false);
        showEvidence(row, item.getJSONArray("evidence"));
        Button edit = button(row, getString(R.string.draft_edit));
        edit.setContentDescription(getString(R.string.draft_edit_field, label));
        edit.setOnClickListener(view -> editField(key, label, unit, value));
        return edit;
    }

    private void editField(String key, String label, String unit, String value) {
        LinearLayout content = column();
        content.setPadding(dp(24), 0, dp(24), 0);
        EditText input = editor();
        input.setText(value);
        input.setSelection(input.length());
        input.setMaxLines(6);
        content.addView(input, new LinearLayout.LayoutParams(-1, -2));
        String title = unit.isEmpty() ? label : getString(R.string.draft_edit_with_unit, label, unit);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.draft_apply_edit, null)
            .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                JSONObject edited = ProtocolCore.editField(this, report.getJSONObject("draft"), key,
                    input.getText().toString());
                if (edited.has("error")) {
                    input.setError(edited.getString("error"));
                    return;
                }
                if (report.has("draft_ms")) edited.put("draft_ms", report.getLong("draft_ms"));
                showDraft(edited);
                dialog.dismiss();
            } catch (Exception | LinkageError error) {
                input.setError(getString(R.string.draft_edit_failed));
            }
        }));
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private EditText editor() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setGravity(Gravity.TOP);
        input.setTextSize(16);
        return input;
    }

    private void showEvidence(LinearLayout row, JSONArray evidence) throws JSONException {
        for (int i = 0; i < evidence.length(); i++) {
            JSONObject pair = evidence.getJSONObject(i);
            showQuote(row, R.string.draft_question, pair.getString("question"));
            showQuote(row, R.string.draft_answer, pair.getString("answer"));
        }
    }

    private void showQuote(LinearLayout row, int caption, String quote) {
        if (!quote.isEmpty()) text(row, getString(caption, quote), 16, false).setTextIsSelectable(true);
    }

    private void disclosure(LinearLayout parent, String label, LinearLayout panel) {
        Button toggle = button(parent, label);
        panel.setVisibility(View.GONE);
        parent.addView(panel);
        toggle.setOnClickListener(view -> {
            boolean expanded = panel.getVisibility() == View.VISIBLE;
            panel.setVisibility(expanded ? View.GONE : View.VISIBLE);
            toggle.setText(expanded ? label : getString(R.string.draft_hide_panel, label));
        });
    }

    private void post(Runnable action) {
        runOnUiThread(() -> { if (!isDestroyed()) action.run(); });
    }

    private void setBusy(boolean value) {
        busy = value;
        spinner.setVisibility(value ? View.VISIBLE : View.GONE);
        updateControls();
        if (value) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void updateControls() {
        boolean canEdit = !busy && transcript != null;
        open.setEnabled(!busy);
        save.setEnabled(canEdit);
        generate.setEnabled(canEdit);
        generate.setText(report == null ? R.string.draft_generate : R.string.draft_regenerate);
        checkedText.setEnabled(canEdit);
        for (Button edit : fieldEdits) edit.setEnabled(canEdit);
    }

    private void generationFailed(Throwable error) {
        setBusy(false);
        status.setText(getString(R.string.draft_failed, error.getMessage()));
    }

    private void selectFile(int request) {
        boolean saving = request == SAVE_SESSION;
        Intent intent = new Intent(saving ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .setType("application/json").addCategory(Intent.CATEGORY_OPENABLE);
        if (saving) intent.putExtra(Intent.EXTRA_TITLE, "inspection-session.json");
        startActivityForResult(intent, request);
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == OPEN_SESSION) openSession(uri);
        else if (request == SAVE_SESSION && transcript != null) saveSession(uri);
    }

    private void openSession(Uri uri) {
        setBusy(true);
        status.setText(R.string.session_reading);
        worker.execute(() -> {
            try {
                JSONObject opened = SessionFiles.open(this, uri);
                post(() -> {
                    try {
                        showSession(opened);
                        status.setText(R.string.session_opened);
                    } catch (JSONException error) {
                        status.setText(R.string.session_open_failed);
                    }
                    setBusy(false);
                });
            } catch (Exception | LinkageError error) {
                fileFailure(R.string.session_open_failed);
            }
        });
    }

    private void saveSession(Uri uri) {
        String raw = transcript;
        String text = checkedText.getText().toString();
        JSONObject draft = report == null ? null : report.optJSONObject("draft");
        setBusy(true);
        status.setText(R.string.session_writing);
        worker.execute(() -> {
            try {
                SessionFiles.save(this, uri, raw, text, draft);
                post(() -> {
                    status.setText(R.string.session_saved);
                    setBusy(false);
                });
            } catch (Exception | LinkageError error) {
                fileFailure(R.string.session_save_failed);
            }
        });
    }

    private void fileFailure(int message) {
        post(() -> {
            status.setText(message);
            setBusy(false);
        });
    }

    @Override public void onBackPressed() {
        if (busy) Toast.makeText(this, R.string.qwen_wait, Toast.LENGTH_SHORT).show();
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        if (transcript != null) {
            try {
                recovery.write(transcript, checkedText.getText().toString(), report);
                state.putString(SCREEN_ID, recovery.id);
            } catch (IOException | JSONException error) {
                Log.w("DraftActivity", "Could not cache the draft screen state", error);
            }
        }
        state.putBoolean("busy", busy);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        if (isFinishing()) recovery.delete();
        super.onDestroy();
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(LinearLayout parent, String label, int size, boolean heading) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setPadding(0, dp(4), 0, dp(4));
        if (heading) {
            view.setTypeface(null, android.graphics.Typeface.BOLD);
            if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        }
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }

    private Button button(LinearLayout parent, String label) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setMinHeight(dp(48));
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }
}
