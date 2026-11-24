package ru.medprotocol.probe;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DraftActivity extends Activity {
    static final String RECOGNITION = "recognition";
    static final String REVIEW_MS = "review_ms";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout draftContent;
    private TextView status;
    private Button retry;
    private ProgressBar spinner;
    private JSONObject recognition;
    private JSONObject report;
    private boolean busy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = column();
        page.setPadding(dp(24), dp(16), dp(24), dp(32));
        scroll.addView(page);

        text(page, getString(R.string.draft_title), 26, true);
        status = text(page, "", 16, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        spinner = new ProgressBar(this);
        spinner.setVisibility(View.GONE);
        page.addView(spinner, new LinearLayout.LayoutParams(-2, -2));
        retry = button(page, getString(R.string.draft_retry));
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(view -> generate());
        draftContent = column();
        setContentView(scroll);

        try {
            recognition = new JSONObject(getIntent().getStringExtra(RECOGNITION));
            showTranscripts(page);
            page.addView(draftContent);
            String prior = state == null ? null : state.getString("draft_report");
            if (prior != null) showDraft(new JSONObject(prior));
            else if (state == null) generate();
            else {
                status.setText(R.string.draft_interrupted);
                retry.setVisibility(View.VISIBLE);
            }
        } catch (Exception error) {
            failure(error);
        }
    }

    private void generate() {
        if (busy || recognition == null) return;
        setBusy(true);
        status.setText(R.string.draft_prepare);
        worker.execute(() -> {
            try {
                JSONObject outcome = ProtocolCore.generateDraft(this, recognition, getIntent().getLongExtra(REVIEW_MS, 0),
                    message -> post(() -> status.setText(message)));
                post(() -> {
                    try { showDraft(outcome); }
                    catch (JSONException error) { failure(error); }
                });
            } catch (Exception | LinkageError error) {
                post(() -> failure(error));
            }
        });
    }

    private void showDraft(JSONObject outcome) throws JSONException {
        JSONObject draft = outcome.getJSONObject("draft");
        JSONObject review = outcome.getJSONObject("review");
        JSONObject values = draft.getJSONObject("fields");
        JSONObject statusLabels = outcome.getJSONObject("status_labels");
        JSONArray fields = outcome.getJSONArray("fields");
        draftContent.removeAllViews();
        text(draftContent, outcome.getString("title"), 18, false);
        showReview(review, fields, values);

        text(draftContent, getString(R.string.draft_fields), 22, true);
        for (int i = 0; i < fields.length(); i++) {
            JSONObject field = fields.getJSONObject(i);
            showField(field, values.getJSONObject(field.getString("key")), statusLabels);
        }
        report = outcome;
        status.setText(getString(R.string.draft_ready, review.getInt("filled"), fields.length(),
            outcome.getLong("draft_ms") / 1000.0));
        setBusy(false);
    }

    private void showReview(JSONObject review, JSONArray fields, JSONObject values) throws JSONException {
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
        if (count != 0) disclosure(draftContent, getString(R.string.draft_review, count), followUps);
    }

    private void showTranscripts(LinearLayout parent) throws JSONException {
        LinearLayout transcripts = column();
        text(transcripts, getString(R.string.draft_raw_text), 18, true);
        text(transcripts, recognition.getString("transcript"), 16, false).setTextIsSelectable(true);
        text(transcripts, getString(R.string.draft_verified_text), 18, true);
        text(transcripts, recognition.getString("text"), 16, false).setTextIsSelectable(true);
        disclosure(parent, getString(R.string.draft_texts), transcripts);
    }

    private void showField(JSONObject field, JSONObject item, JSONObject statusLabels) throws JSONException {
        LinearLayout row = column();
        row.setPadding(0, dp(8), 0, dp(16));
        draftContent.addView(row);
        text(row, field.getString("label"), 18, true);
        String value = item.getString("value");
        if (!value.isEmpty()) {
            String unit = field.getString("unit");
            text(row, unit.isEmpty() ? value : getString(R.string.draft_value_with_unit, value, unit), 16, false);
        }
        text(row, statusLabels.getString(item.getString("status")), 16, false);
        showEvidence(row, item.getJSONArray("evidence"));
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
        retry.setVisibility(View.GONE);
        if (value) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void failure(Throwable error) {
        setBusy(false);
        status.setText(getString(R.string.draft_failed, error.getMessage()));
        retry.setVisibility(recognition == null ? View.GONE : View.VISIBLE);
    }

    @Override public void onBackPressed() {
        if (busy) Toast.makeText(this, R.string.qwen_wait, Toast.LENGTH_SHORT).show();
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        if (report != null) state.putString("draft_report", report.toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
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
