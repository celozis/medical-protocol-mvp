package ru.medprotocol.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup.MarginLayoutParams;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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

import static ru.medprotocol.probe.ScreenUi.Action.*;

public final class DraftActivity extends Activity {
    private static final String SCREEN_ID = "draft_screen_id";
    private static final String INITIAL_MODEL = "initial_model";
    private static final int OPEN_SESSION = 1;
    private static final int SAVE_SESSION = 2;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ScreenUi ui;
    private LinearLayout summary, followUpContent, draftContent, transcriptCard, transcriptPanel, emptyFields;
    private TextView status, stale, rawText, duration;
    private EditText checkedText;
    private Button generate, open, save, transcriptToggle, modelChoice;
    private ProgressBar spinner;
    private List<Button> fieldEdits = new ArrayList<>();
    private String transcript;
    private JSONObject report;
    private DraftScreenState recovery;
    private boolean busy;

    static Intent newDraft(Context context, String transcript, String checkedText, String modelId)
            throws IOException, JSONException {
        DraftScreenState initial = new DraftScreenState(context, null);
        initial.write(transcript, checkedText, null);
        return new Intent(context, DraftActivity.class).putExtra(SCREEN_ID, initial.id).putExtra(INITIAL_MODEL, modelId);
    }

    static Intent importedSession(Context context, JSONObject opened) throws IOException, JSONException {
        DraftScreenState initial = new DraftScreenState(context, null);
        initial.write(opened.getString("transcript"), opened.getString("text"),
            opened.isNull("report") ? null : opened.getJSONObject("report"));
        return new Intent(context, DraftActivity.class).putExtra(SCREEN_ID, initial.id);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String savedId = state == null ? getIntent().getStringExtra(SCREEN_ID) : state.getString(SCREEN_ID);
        recovery = new DraftScreenState(this, savedId);
        ui = new ScreenUi(this);
        LinearLayout page = ui.page();
        ui.back(page, this::onBackPressed);
        ui.heading(page, getString(R.string.draft_title), 34, 12);

        LinearLayout overview = ui.card(page, 16);
        summary = ui.column();
        ui.add(overview, summary, 0);
        summary.setVisibility(View.GONE);
        status = ui.text(overview, "", 15, false, R.color.ui_muted, 0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        spinner = ui.progress(overview, true, 8);
        stale = ui.text(overview, getString(R.string.draft_stale), 15, true, R.color.ui_warning, 8);
        ui.badge(stale, 0, R.color.ui_warning, R.color.ui_warning_surface);
        stale.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stale.setVisibility(View.GONE);
        save = ui.button(overview, getString(R.string.session_save), R.drawable.ui_save, PRIMARY, 12);
        save.setOnClickListener(view -> selectFile(SAVE_SESSION));
        followUpContent = ui.column();
        ui.add(page, followUpContent, 0);
        transcriptCard = ui.column();
        ui.add(page, transcriptCard, 12);
        addTranscripts(transcriptCard);
        LinearLayout actions = ui.column();
        ui.disclosure(page, getString(R.string.draft_actions), getString(R.string.draft_actions), actions, 8, savedId == null);
        if (TrialModels.enabled(this)) {
            modelChoice = ui.button(actions, TrialModels.choiceLabel(this), R.drawable.ui_tools, SECONDARY, 8);
            modelChoice.setOnClickListener(view -> TrialModels.choose(this, id -> {
                modelChoice.setText(TrialModels.choiceLabel(this));
                if (transcript != null) DraftModelRuntime.prepare(this, id);
            }));
        }
        generate = ui.button(actions, getString(R.string.draft_generate), R.drawable.ui_arrow, PRIMARY, 8);
        generate.setOnClickListener(view -> requestGeneration(TrialModels.selected(this)));
        open = ui.button(actions, getString(R.string.session_open), R.drawable.ui_folder, SECONDARY, 8);
        open.setOnClickListener(view -> selectFile(OPEN_SESSION));
        duration = ui.text(actions, "", 14, false, R.color.ui_muted, 8);
        duration.setVisibility(View.GONE);
        draftContent = ui.column();
        ui.add(page, draftContent, 0);
        updateControls();

        try {
            if (savedId != null) {
                showSession(recovery.read());
                if (state == null && getIntent().hasExtra(INITIAL_MODEL)) {
                    requestGeneration(getIntent().getStringExtra(INITIAL_MODEL));
                } else if (state == null) {
                    status.setText(R.string.session_opened);
                } else if (state.getBoolean("busy")) status.setText(R.string.draft_interrupted);
            } else {
                status.setText(R.string.session_choose);
                if (state == null) selectFile(OPEN_SESSION);
            }
        } catch (IOException | JSONException error) {
            status.setText(R.string.session_restore_failed);
        }
    }

    private void requestGeneration(String modelId) {
        if (busy || transcript == null) return;
        String text = checkedText.getText().toString();
        if (text.trim().isEmpty()) {
            if (transcriptPanel.getVisibility() != View.VISIBLE) transcriptToggle.performClick();
            checkedText.setError(getString(R.string.draft_empty_text));
            checkedText.requestFocus();
            ui.scrollTo(checkedText);
            return;
        }
        if (!TrialModels.canGenerate(this, modelId)) return;
        if (report == null) {
            generate(text, modelId);
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(R.string.draft_replace_title)
            .setMessage(R.string.draft_replace_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.draft_regenerate, (dialog, button) -> generate(text, modelId))
            .show();
    }

    private void generate(String text, String modelId) {
        setBusy(true);
        status.setText(R.string.draft_prepare);
        ui.scrollTo(status);
        worker.execute(() -> {
            try {
                JSONObject outcome = ProtocolCore.generateDraft(this, text, modelId, null,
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
        LinearLayout panel = ui.column();
        LinearLayout summaryContent = ui.column();
        LinearLayout followUps = ui.column();
        LinearLayout unfilled = ui.column();
        List<Button> edits = new ArrayList<>();
        String elapsed = "";
        if (outcome != null) {
            JSONObject draft = outcome.getJSONObject("draft");
            JSONObject review = outcome.getJSONObject("review");
            JSONObject values = draft.getJSONObject("fields");
            JSONObject statusLabels = outcome.getJSONObject("status_labels");
            JSONArray fields = outcome.getJSONArray("fields");
            ui.text(summaryContent, outcome.getString("title"), 16, false, R.color.ui_ink, 0);
            int filled = review.getInt("filled");
            int percentage = fields.length() == 0 ? 0 : Math.round(filled * 100f / fields.length());
            ui.text(summaryContent, getString(R.string.draft_completion), 14, true, R.color.ui_muted, 12);
            TextView percentageLabel = ui.text(summaryContent, getString(R.string.draft_percentage, percentage),
                34, true, R.color.ui_positive, 0);
            percentageLabel.setContentDescription(getString(R.string.draft_progress_description, percentage));
            ui.progress(summaryContent, false, 4).setProgress(percentage);
            ui.text(summaryContent, getString(R.string.draft_ready, filled, fields.length()), 15, false, R.color.ui_muted, 4);
            if (outcome.has("draft_ms")) {
                elapsed = getString(R.string.draft_duration, outcome.getLong("draft_ms") / 1000.0);
                if (outcome.has("preload_state")) {
                    JSONArray blocks = outcome.getJSONArray("qwen_blocks");
                    long generationMs = 0;
                    for (int i = 0; i < blocks.length(); i++) generationMs += blocks.getJSONObject(i).getLong("generation_ms");
                    elapsed += "\n" + getString(R.string.trial_draft_timings, outcome.getString("model_name"),
                        outcome.getLong("background_load_ms") / 1000.0, outcome.getLong("wait_for_model_ms") / 1000.0,
                        blocks.getJSONObject(0).getLong("first_token_after_load_ms") / 1000.0, generationMs / 1000.0);
                }
            }
            showReview(followUps, review, fields, values);

            ui.heading(panel, getString(R.string.draft_fields), 22, 20);
            int emptyCount = 0;
            for (int i = 0; i < fields.length(); i++) {
                JSONObject field = fields.getJSONObject(i);
                JSONObject item = values.getJSONObject(field.getString("key"));
                boolean isEmpty = item.getString("value").isEmpty() && item.getJSONArray("evidence").length() == 0;
                if (isEmpty) emptyCount++;
                edits.add(showField(isEmpty ? unfilled : panel, field, item, statusLabels));
            }
            if (emptyCount > 0) {
                String label = getString(R.string.draft_empty_fields, emptyCount);
                boolean wasExpanded = emptyFields != null && emptyFields.getVisibility() == View.VISIBLE;
                ui.disclosure(panel, label, getString(R.string.draft_hide_panel, label), unfilled, 12, wasExpanded);
            }
        }
        summary.removeAllViews();
        ui.add(summary, summaryContent, 0);
        summary.setVisibility(outcome == null ? View.GONE : View.VISIBLE);
        MarginLayoutParams statusLayout = (MarginLayoutParams) status.getLayoutParams();
        statusLayout.topMargin = ui.dp(outcome == null ? 0 : 8);
        status.setLayoutParams(statusLayout);
        duration.setText(elapsed);
        duration.setVisibility(elapsed.isEmpty() ? View.GONE : View.VISIBLE);
        followUpContent.removeAllViews();
        ui.add(followUpContent, followUps, 0);
        draftContent.removeAllViews();
        ui.add(draftContent, panel, 0);
        emptyFields = outcome == null ? null : unfilled;
        fieldEdits = edits;
        report = outcome;
        updateFreshness();
        updateControls();
    }

    private void showReview(LinearLayout panel, JSONObject review, JSONArray fields, JSONObject values) throws JSONException {
        LinearLayout followUps = ui.column();
        int conflicts = 0;
        for (int i = 0; i < fields.length(); i++) {
            JSONObject field = fields.getJSONObject(i);
            JSONObject item = values.getJSONObject(field.getString("key"));
            if (item.getString("status").equals("review")) {
                if (conflicts++ == 0) ui.heading(followUps, getString(R.string.draft_review_conflicts), 18, 12);
                LinearLayout conflict = ui.card(followUps, 8);
                ui.heading(conflict, field.getString("label"), 16, 0);
                showEvidence(conflict, item.getJSONArray("evidence"));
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
            LinearLayout row = ui.card(followUps, 8);
            ui.text(row, question.getString("status"), 14, true, R.color.ui_warning, 0);
            ui.text(row, followUp, 16, false, R.color.ui_ink, 4);
            showQuote(row, R.string.draft_question, question.getString("asked"));
            showQuote(row, R.string.draft_answer, question.getString("answer"));
            count++;
        }
        JSONArray notes = review.getJSONArray("follow_ups");
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.getJSONObject(i);
            String prompt = note.getString("text");
            if (represented.contains(note.getString("field_key") + "\n" + prompt)) continue;
            LinearLayout row = ui.card(followUps, 8);
            ui.text(row, note.getString("recipient"), 14, true, R.color.ui_muted, 0);
            ui.text(row, prompt, 16, false, R.color.ui_ink, 4);
            count++;
        }
        if (count != 0) disclosure(panel, getString(R.string.draft_review, count), followUps, 12);
    }

    private void addTranscripts(LinearLayout parent) {
        transcriptPanel = ui.column();
        LinearLayout transcripts = ui.card(transcriptPanel, 8);
        TextView checkedLabel = ui.heading(transcripts, getString(R.string.draft_verified_text), 18, 0);
        checkedText = ui.editor(4);
        checkedText.setId(View.generateViewId());
        checkedLabel.setLabelFor(checkedText.getId());
        checkedText.setSaveEnabled(false);
        checkedText.setHint(R.string.main_review_edit_hint);
        ui.add(transcripts, checkedText, 8);
        ui.heading(transcripts, getString(R.string.draft_raw_text), 18, 16);
        rawText = ui.text(transcripts, "", 16, false, R.color.ui_muted, 4);
        rawText.setTextIsSelectable(true);
        checkedText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateFreshness(); }
            @Override public void afterTextChanged(Editable value) { }
        });
        String label = getString(R.string.draft_texts);
        transcriptToggle = ui.disclosure(parent, label, getString(R.string.draft_hide_panel, label), transcriptPanel, 0);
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
        LinearLayout row = ui.card(panel, 8);
        String label = field.getString("label");
        String key = field.getString("key");
        String unit = field.getString("unit");
        ui.heading(row, label, 18, 0);
        String value = item.getString("value");
        if (!value.isEmpty()) {
            ui.text(row, unit.isEmpty() ? value : getString(R.string.draft_value_with_unit, value, unit),
                16, false, R.color.ui_ink, 4);
        }
        String status = item.getString("status");
        String fieldStatus = item.optBoolean("manual_clear") ? getString(R.string.draft_manual_clear)
            : statusLabels.getString(status);
        int fieldTone = "review".equals(status) ? R.color.ui_warning : value.isEmpty() ? R.color.ui_muted : R.color.ui_positive;
        ui.text(row, fieldStatus, 14, true, fieldTone, 4);
        JSONArray evidence = item.getJSONArray("evidence");
        if (evidence.length() > 0) {
            LinearLayout quotes = ui.column();
            showEvidence(quotes, evidence);
            ui.disclosure(row, getString(R.string.draft_quotes), getString(R.string.draft_hide_quotes), quotes, 12);
        }
        Button edit = ui.button(row, getString(R.string.draft_edit), R.drawable.ui_edit, QUIET, 8);
        edit.setTag(key);
        edit.setContentDescription(getString(R.string.draft_edit_field, label));
        edit.setOnClickListener(view -> editField(key, label, unit, value));
        return edit;
    }

    private void editField(String key, String label, String unit, String value) {
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(24), 0, ui.dp(24), ui.dp(8));
        EditText input = ui.editor(2);
        input.setHint(R.string.draft_edit_hint);
        input.setText(value);
        input.setSelection(input.length());
        input.setMaxLines(6);
        ui.add(content, input, 8);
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
                for (Button edit : fieldEdits) {
                    if (key.equals(edit.getTag())) {
                        if (edit.isInTouchMode()) ui.scrollTo(edit);
                        else edit.requestFocus();
                        break;
                    }
                }
            } catch (Exception | LinkageError error) {
                input.setError(getString(R.string.draft_edit_failed));
            }
        }));
        input.requestFocus();
        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.getWindow().setDimAmount(Color.alpha(ui.color(R.color.ui_scrim)) / 255f);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setMinHeight(ui.dp(48));
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setMinHeight(ui.dp(48));
    }

    private void showEvidence(LinearLayout row, JSONArray evidence) throws JSONException {
        for (int i = 0; i < evidence.length(); i++) {
            JSONObject pair = evidence.getJSONObject(i);
            showQuote(row, R.string.draft_question, pair.getString("question"));
            showQuote(row, R.string.draft_answer, pair.getString("answer"));
        }
    }

    private void showQuote(LinearLayout row, int caption, String quote) {
        if (!quote.isEmpty()) ui.text(row, getString(caption, quote), 16, false, R.color.ui_muted, 8)
            .setTextIsSelectable(true);
    }

    private void disclosure(LinearLayout parent, String label, LinearLayout panel, int gap) {
        ui.disclosure(parent, label, getString(R.string.draft_hide_panel, label), panel, gap);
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
        save.setVisibility(transcript == null ? View.GONE : View.VISIBLE);
        save.setEnabled(canEdit);
        ui.styleButton(save, R.drawable.ui_save, report == null ? SECONDARY : PRIMARY);
        generate.setVisibility(transcript == null ? View.GONE : View.VISIBLE);
        generate.setEnabled(canEdit);
        if (modelChoice != null) {
            modelChoice.setVisibility(transcript == null ? View.GONE : View.VISIBLE);
            modelChoice.setEnabled(canEdit);
        }
        generate.setText(report == null ? R.string.draft_generate : R.string.draft_regenerate);
        ui.styleButton(generate, R.drawable.ui_arrow, report == null ? PRIMARY : SECONDARY);
        transcriptCard.setVisibility(transcript == null ? View.GONE : View.VISIBLE);
        checkedText.setEnabled(canEdit);
        for (Button edit : fieldEdits) edit.setEnabled(canEdit);
    }

    private void generationFailed(Throwable error) {
        setBusy(false);
        status.setText(getString(R.string.draft_failed, error.getMessage()));
    }

    private void selectFile(int request) {
        startActivityForResult(SessionFiles.picker(request == SAVE_SESSION ? "inspection-session.json" : null), request);
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == OPEN_SESSION) openSession(uri);
        else if (request == SAVE_SESSION && transcript != null) saveSession(uri);
    }

    private void openSession(Uri uri) {
        DraftModelRuntime.clear(this);
        setBusy(true);
        status.setText(R.string.session_reading);
        ui.scrollTo(status);
        worker.execute(() -> {
            try {
                SessionFiles.Document file = SessionFiles.read(this, uri);
                if (file.isChecklist()) {
                    ChecklistSession opened = file.checklist(ChecklistCatalog.load(this));
                    post(() -> {
                        try {
                            ((ProtocolApplication) getApplication()).checklistStore.save(opened);
                            startActivity(ChecklistActivity.resumeIntent(this));
                            if (transcript == null) finish();
                            else status.setText(R.string.session_opened);
                        } catch (IOException | JSONException error) {
                            status.setText(R.string.session_open_failed);
                        }
                        setBusy(false);
                    });
                    return;
                }
                JSONObject opened = file.conversation(this);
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

    @Override protected void onResume() {
        super.onResume();
        if (modelChoice != null) modelChoice.setText(TrialModels.choiceLabel(this));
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

}
