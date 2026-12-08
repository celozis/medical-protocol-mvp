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
import android.os.Build;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private LinearLayout header, footer, summary, tabs, followUpContent, draftContent, transcriptCard;
    private TextView status, stale, rawText, duration;
    private EditText checkedText;
    private Button generate, open, save, saveCopy, reviewText, backToDraft, refreshDraft, modelChoice;
    private Button allFields, followUpsTab;
    private ProgressBar spinner;
    private List<Button> fieldEdits = new ArrayList<>();
    private String transcript;
    private JSONObject report;
    private DraftScreenState recovery;
    private boolean busy, reviewingText, showingFollowUps, retryGeneration;
    private int headerStep = -1;
    private int clarificationCount;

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
        header = ui.column();
        footer = ui.column();
        LinearLayout page = ui.guidedPage(header, footer);
        backToDraft = ui.button(page, getString(R.string.draft_back_to_fields), R.drawable.ui_back, QUIET, 0);
        backToDraft.setOnClickListener(v -> {
            if (report != null) showText(false);
            else onBackPressed();
        });
        reviewText = ui.button(page, getString(R.string.draft_review_text), R.drawable.ui_back, QUIET, 0);
        reviewText.setOnClickListener(v -> showText(true));
        status = ui.text(page, "", 15, false, R.color.ui_muted, 0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        spinner = ui.progress(page, true, 8);
        summary = ui.column();
        ui.add(page, summary, 8);
        stale = ui.text(page, getString(R.string.draft_stale), 15, true, R.color.ui_warning, 8);
        ui.badge(stale, 0, R.color.ui_warning, R.color.ui_warning_surface);
        stale.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stale.setVisibility(View.GONE);
        LinearLayout actions = ui.column();
        String actionsLabel = getString(R.string.draft_actions);
        ui.disclosure(page, actionsLabel, getString(R.string.draft_hide_panel, actionsLabel), actions, 12, savedId == null);
        tabs = new LinearLayout(this);
        ui.add(page, tabs, 12);
        allFields = tab(R.string.draft_fields, false);
        followUpsTab = tab(R.string.draft_follow_ups, true);
        followUpContent = ui.column();
        ui.add(page, followUpContent, 0);
        draftContent = ui.column();
        ui.add(page, draftContent, 0);
        transcriptCard = ui.column();
        ui.add(page, transcriptCard, 12);
        addTranscripts(transcriptCard);
        if (TrialModels.enabled(this)) {
            modelChoice = ui.button(actions, TrialModels.choiceLabel(this), R.drawable.ui_tools, SECONDARY, 8);
            modelChoice.setOnClickListener(view -> TrialModels.choose(this, id -> {
                modelChoice.setText(TrialModels.choiceLabel(this));
                if (transcript != null) DraftModelRuntime.prepare(this, id);
            }));
        }
        saveCopy = ui.button(actions, getString(R.string.session_save), R.drawable.ui_save, SECONDARY, 8);
        saveCopy.setOnClickListener(view -> selectFile(SAVE_SESSION));
        open = ui.button(actions, getString(R.string.session_open), R.drawable.ui_folder, SECONDARY, 8);
        open.setOnClickListener(view -> selectFile(OPEN_SESSION));
        duration = ui.text(actions, "", 14, false, R.color.ui_muted, 8);
        duration.setVisibility(View.GONE);
        footer.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(8));
        ui.divider(footer);
        save = ui.button(footer, getString(R.string.audio_save_session), R.drawable.ui_save, PRIMARY, 8);
        save.setOnClickListener(view -> selectFile(SAVE_SESSION));
        generate = ui.button(footer, getString(R.string.draft_generate), R.drawable.ui_arrow, PRIMARY, 8);
        generate.setOnClickListener(view -> requestGeneration(TrialModels.selected(this)));
        refreshDraft = ui.button(footer, getString(R.string.draft_update), R.drawable.ui_arrow, PRIMARY, 8);
        refreshDraft.setOnClickListener(v -> showText(true));
        updateControls();

        try {
            if (savedId != null) {
                showSession(recovery.read());
                if (state != null) {
                    reviewingText = state.getBoolean("reviewing_text");
                    showingFollowUps = state.getBoolean("showing_follow_ups");
                    retryGeneration = state.getBoolean("retry_generation") || state.getBoolean("busy") && report == null;
                    updateControls();
                }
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

    private Button tab(int label, boolean followUps) {
        Button button = ui.button(tabs, getString(label), 0, SECONDARY, 0);
        LinearLayout.LayoutParams placement = new LinearLayout.LayoutParams(0, -2, 1);
        if (followUps) placement.setMarginStart(ui.dp(6));
        button.setLayoutParams(placement);
        button.setOnClickListener(v -> {
            showingFollowUps = followUps;
            updateControls();
        });
        return button;
    }

    private void labelTab(Button button, String title, boolean selected) {
        button.setText(selected ? getString(R.string.draft_selected_tab, title) : title);
        if (Build.VERSION.SDK_INT >= 30) button.setStateDescription(selected ? getString(R.string.draft_tab_selected) : null);
        button.setSelected(selected);
    }

    private void showText(boolean show) {
        if (busy) return;
        reviewingText = show;
        updateControls();
        ui.scrollToTop();
    }

    private void requestGeneration(String modelId) {
        if (busy || transcript == null) return;
        String text = checkedText.getText().toString();
        if (text.trim().isEmpty()) {
            showText(true);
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
        reviewingText = true;
        retryGeneration = false;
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
                        reviewingText = false;
                        showingFollowUps = false;
                        status.setText(R.string.draft_generated);
                        setBusy(false);
                        ui.scrollToTop();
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
        List<Button> edits = new ArrayList<>();
        String elapsed = "";
        int pending = 0;
        if (outcome != null) {
            JSONObject draft = outcome.getJSONObject("draft");
            JSONObject review = outcome.getJSONObject("review");
            JSONObject values = draft.getJSONObject("fields");
            JSONObject statusLabels = outcome.getJSONObject("status_labels");
            JSONArray fields = outcome.getJSONArray("fields");
            ui.text(summaryContent, getString(R.string.draft_ready, review.getInt("filled"), fields.length()),
                17, true, R.color.ui_ink, 0);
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

            Map<String, LinearLayout> notes = followUpNotes(review);
            for (int i = 0; i < fields.length(); i++) {
                JSONObject field = fields.getJSONObject(i);
                String key = field.getString("key");
                JSONObject item = values.getJSONObject(key);
                LinearLayout guidance = notes.remove(key);
                edits.add(showField(panel, field, item, statusLabels, null));
                if (guidance != null || item.getString("value").isEmpty() || "review".equals(item.getString("status"))) {
                    edits.add(showField(followUps, field, item, statusLabels, guidance));
                    pending++;
                }
            }
            for (LinearLayout extra : notes.values()) {
                ui.add(followUps, extra, 10);
                pending++;
            }
            if (pending == 0) ui.text(followUps, getString(R.string.draft_no_follow_ups), 16, false, R.color.ui_muted, 12);
        }
        clarificationCount = pending;
        summary.removeAllViews();
        ui.add(summary, summaryContent, 0);
        duration.setText(elapsed);
        duration.setVisibility(elapsed.isEmpty() ? View.GONE : View.VISIBLE);
        followUpContent.removeAllViews();
        ui.add(followUpContent, followUps, 0);
        draftContent.removeAllViews();
        ui.add(draftContent, panel, 0);
        fieldEdits = edits;
        report = outcome;
        updateFreshness();
        updateControls();
    }

    private Map<String, LinearLayout> followUpNotes(JSONObject review) throws JSONException {
        Map<String, LinearLayout> notes = new LinkedHashMap<>();
        Set<String> represented = new HashSet<>();
        JSONArray questions = review.getJSONArray("questions");
        for (int i = 0; i < questions.length(); i++) {
            JSONObject question = questions.getJSONObject(i);
            String followUp = question.getString("follow_up");
            if (followUp.isEmpty()) continue;
            String key = question.getString("field_key");
            represented.add(key + "\n" + followUp);
            LinearLayout row = notes.computeIfAbsent(key, id -> ui.column());
            ui.text(row, question.getString("status"), 14, true, R.color.ui_warning, 8);
            ui.text(row, followUp, 16, false, R.color.ui_ink, 4);
            showQuote(row, R.string.draft_question, question.getString("asked"));
            showQuote(row, R.string.draft_answer, question.getString("answer"));
        }
        JSONArray followUps = review.getJSONArray("follow_ups");
        for (int i = 0; i < followUps.length(); i++) {
            JSONObject note = followUps.getJSONObject(i);
            String key = note.getString("field_key");
            String prompt = note.getString("text");
            if (represented.contains(key + "\n" + prompt)) continue;
            LinearLayout row = notes.computeIfAbsent(key, id -> ui.column());
            ui.text(row, note.getString("recipient"), 14, true, R.color.ui_muted, 8);
            ui.text(row, prompt, 16, false, R.color.ui_ink, 4);
        }
        return notes;
    }

    private void addTranscripts(LinearLayout parent) {
        TextView checkedLabel = ui.heading(parent, getString(R.string.draft_verified_text), 18, 0);
        ui.text(parent, getString(R.string.main_review_hint), 15, false, R.color.ui_muted, 4);
        checkedText = ui.editor(7);
        checkedText.setMaxLines(10);
        checkedText.setId(View.generateViewId());
        checkedLabel.setLabelFor(checkedText.getId());
        checkedText.setSaveEnabled(false);
        checkedText.setHint(R.string.main_review_edit_hint);
        ui.add(parent, checkedText, 8);
        LinearLayout raw = ui.column();
        rawText = ui.text(raw, "", 16, false, R.color.ui_muted, 8);
        rawText.setTextIsSelectable(true);
        checkedText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateFreshness(); }
            @Override public void afterTextChanged(Editable value) { }
        });
        disclosure(parent, getString(R.string.draft_raw_text), raw, 12);
    }

    private void showSession(JSONObject session) throws JSONException {
        String raw = session.getString("transcript");
        String text = session.getString("text");
        showDraft(session.isNull("report") ? null : session.getJSONObject("report"));
        transcript = raw;
        rawText.setText(raw);
        checkedText.setText(text);
        reviewingText = showingFollowUps = retryGeneration = false;
        updateControls();
    }

    private void updateFreshness() {
        stale.setVisibility(report != null && !reviewingText && isStale() ? View.VISIBLE : View.GONE);
    }

    private boolean isStale() {
        return report != null && !report.optJSONObject("draft").optString("source_text").contentEquals(checkedText.getText());
    }

    private Button showField(LinearLayout panel, JSONObject field, JSONObject item, JSONObject statusLabels,
                             LinearLayout guidance)
            throws JSONException {
        LinearLayout row = ui.column();
        ui.add(panel, row, 12);
        ui.divider(row);
        String label = field.getString("label");
        String key = field.getString("key");
        String unit = field.getString("unit");
        ui.heading(row, label, 18, 10);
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
        if (guidance != null) ui.add(row, guidance, 4);
        Button edit = ui.button(row, getString(value.isEmpty() ? R.string.draft_enter_value : R.string.draft_edit),
            R.drawable.ui_edit, QUIET, 8);
        edit.setTag(key);
        edit.setContentDescription(getString(value.isEmpty() ? R.string.draft_enter_field : R.string.draft_edit_field, label));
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
                    if (key.equals(edit.getTag()) && edit.isShown()) {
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
        boolean textStep = transcript != null && (reviewingText || report == null);
        boolean draftStep = report != null && !textStep;
        boolean outdated = isStale();
        int step = transcript == null ? 0 : textStep ? 2 : 3;
        if (step != headerStep) {
            ui.audioHeader(header, step == 0 ? R.string.session_open : textStep ? R.string.main_review : R.string.draft_title, step);
            headerStep = step;
        }
        backToDraft.setText(report != null ? R.string.draft_back_to_fields : R.string.ui_back);
        backToDraft.setVisibility(!draftStep && !busy ? View.VISIBLE : View.GONE);
        reviewText.setVisibility(draftStep && !busy ? View.VISIBLE : View.GONE);
        summary.setVisibility(draftStep ? View.VISIBLE : View.GONE);
        tabs.setVisibility(draftStep ? View.VISIBLE : View.GONE);
        allFields.setEnabled(!busy);
        followUpsTab.setEnabled(!busy);
        labelTab(allFields, getString(R.string.draft_fields), !showingFollowUps);
        labelTab(followUpsTab, getString(R.string.draft_review, clarificationCount), showingFollowUps);
        draftContent.setVisibility(draftStep && !showingFollowUps ? View.VISIBLE : View.GONE);
        followUpContent.setVisibility(draftStep && showingFollowUps ? View.VISIBLE : View.GONE);
        open.setEnabled(!busy);
        saveCopy.setVisibility(transcript != null && (textStep || outdated) ? View.VISIBLE : View.GONE);
        saveCopy.setEnabled(canEdit);
        save.setVisibility(draftStep && !outdated && !busy ? View.VISIBLE : View.GONE);
        refreshDraft.setVisibility(draftStep && outdated && !busy ? View.VISIBLE : View.GONE);
        generate.setVisibility(textStep && !busy ? View.VISIBLE : View.GONE);
        footer.setVisibility(canEdit ? View.VISIBLE : View.GONE);
        if (modelChoice != null) {
            modelChoice.setVisibility(transcript == null ? View.GONE : View.VISIBLE);
            modelChoice.setEnabled(canEdit);
        }
        generate.setText(retryGeneration ? R.string.draft_retry
            : report == null ? R.string.draft_generate : R.string.draft_regenerate);
        transcriptCard.setVisibility(textStep ? View.VISIBLE : View.GONE);
        checkedText.setEnabled(canEdit);
        for (Button edit : fieldEdits) edit.setEnabled(canEdit);
        updateFreshness();
    }

    private void generationFailed(Throwable error) {
        Log.e("DraftActivity", "Could not generate draft", error);
        retryGeneration = true;
        setBusy(false);
        status.setText(R.string.draft_retry_failed);
        ui.scrollToTop();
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
        else if (reviewingText && report != null) showText(false);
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
        state.putBoolean("reviewing_text", reviewingText);
        state.putBoolean("showing_follow_ups", showingFollowUps);
        state.putBoolean("retry_generation", retryGeneration);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        if (isFinishing()) recovery.delete();
        super.onDestroy();
    }

}
