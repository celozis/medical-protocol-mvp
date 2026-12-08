package ru.medprotocol.probe;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static ru.medprotocol.probe.ScreenUi.Action.*;

public final class ChecklistActivity extends Activity implements ChecklistCapture.Listener {
    private static final String RESUME = "resume_checklist";
    private static final int OPEN = 1, SAVE = 2, SAVE_AND_NEW = 3, MIC = 4;
    private static final long EDIT_SAVE_DELAY_MS = 250;

    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable autosave = this::flushEdits;
    private final List<View> fileControls = new ArrayList<>();
    private final Map<Integer, Button> statusRows = new LinkedHashMap<>();
    private final Map<String, FieldViews> fields = new LinkedHashMap<>();
    private final List<RadioButton> gateControls = new ArrayList<>();
    private record FieldViews(EditText input, Button record, TextView notApplicable) {}
    private ScreenUi ui;
    private ChecklistCatalog catalog;
    private ChecklistStore store;
    private ChecklistSession session;
    private ChecklistAudio audio;
    private ChecklistCapture capture;
    private boolean showingSession, openedFromSummary, fileBusy, editsPending, autosaveFailed, updatingEditor;
    private Runnable pendingMove;
    private TextView message;
    private String recordingField;
    private Button completion, retry;
    private LinearLayout recovery;
    private TextView captureLabel;
    private int notice, seconds;

    static Intent resumeIntent(Context context) {
        return new Intent(context, ChecklistActivity.class).putExtra(RESUME, true);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ScreenUi(this);
        ProtocolApplication app = (ProtocolApplication) getApplication();
        store = app.checklistStore;
        audio = app.checklistAudio;
        capture = new ChecklistCapture(audio, getCacheDir(), this);
        try {
            catalog = ChecklistCatalog.load(this);
            session = store.load(catalog);
        } catch (IOException | JSONException error) {
            notice = R.string.checklist_restore_failed;
            Log.w("ChecklistActivity", "Could not restore checklist", error);
        }
        showingSession = session != null && (state == null
            ? getIntent().getBooleanExtra(RESUME, false) : state.getBoolean(RESUME));
        openedFromSummary = state != null && state.getBoolean("from_summary");
        render();
    }

    private void render() {
        fileControls.clear();
        fields.clear();
        gateControls.clear();
        completion = retry = null;
        captureLabel = null;
        recovery = null;
        LinearLayout footer = showingSession && !session.summary ? ui.column() : null;
        LinearLayout header = ui.column();
        LinearLayout page = ui.guidedPage(header, footer);
        if (footer == null) ui.back(page, this::onBackPressed);
        if (!showingSession) showMenu(page, header);
        else if (session.summary) showSummary(page, header);
        else showBlock(page, header, footer);
        refresh();
    }

    private void showHeader(LinearLayout header, String title) {
        ui.text(header, getString(R.string.app_name), 14, true, R.color.ui_step_muted, 0);
        ui.heading(header, title, 28, R.color.ui_step_text, 6);
    }

    private void showMenu(LinearLayout page, LinearLayout header) {
        showHeader(header, getString(R.string.checklist_title));
        addMessage(page);
        if (catalog == null) return;
        if (session != null) {
            action(page, R.string.checklist_resume, R.drawable.ui_arrow, PRIMARY, 16, this::resumeSession);
        }
        action(page, R.string.checklist_new, R.drawable.ui_clipboard, session == null ? PRIMARY : SECONDARY,
            12, this::requestNew);
        action(page, R.string.session_open, R.drawable.ui_folder, SECONDARY, 8, () -> pick(OPEN));
    }

    private void showBlock(LinearLayout page, LinearLayout header, LinearLayout footer) {
        int index = catalog.sectionIndex(session.itemId);
        ChecklistCatalog.Section section = catalog.sections.get(index);
        showHeader(header, section.shortTitle());
        ui.text(header, getString(R.string.checklist_position, index + 1, catalog.sections.size()),
            14, true, R.color.ui_step_muted, 8);
        ui.stepProgress(header, index, catalog.sections.size());
        LinearLayout toolbar = buttonRow(page, 0);
        rowAction(toolbar, R.string.ui_back, QUIET, this::onBackPressed);
        rowAction(toolbar, R.string.checklist_statuses, QUIET, this::showStatuses);
        renderSection(page, section, true);
        if (index + 1 < catalog.sections.size()) {
            action(page, R.string.checklist_review, 0, QUIET, 10, this::finishExam);
        }
        LinearLayout actions = ui.column();
        ui.disclosure(page, getString(R.string.checklist_actions), getString(R.string.checklist_hide_actions),
            actions, 12);
        sessionActions(actions);

        footer.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(8));
        ui.divider(footer);
        captureLabel = ui.text(footer, "", 14, true, R.color.ui_ink, 4);
        addMessage(footer);
        recovery = ui.column();
        ui.add(footer, recovery, 0);
        retry = action(recovery, R.string.checklist_retry, R.drawable.ui_microphone, PRIMARY, 4, this::retryCapture);
        LinearLayout alternatives = buttonRow(recovery, 4);
        rowAction(alternatives, R.string.checklist_manual, QUIET, this::manualAfterFailure);
        rowAction(alternatives, R.string.checklist_continue_empty, SECONDARY, this::continueAfterFailure);
        if (index + 1 < catalog.sections.size()) {
            String label = getString(R.string.checklist_next, catalog.sections.get(index + 1).shortTitle());
            Button next = action(footer, label, R.drawable.ui_arrow, PRIMARY, 8, () -> openBlock(index + 1));
            next.setId(R.id.checklist_next_block);
        } else action(footer, R.string.checklist_review, R.drawable.ui_arrow, PRIMARY, 8, this::finishExam);
    }

    private void finishExam() { move(() -> navigate(session.itemId, true)); }

    private void retryCapture() {
        if (capture.state() == ChecklistCapture.State.FAILED && capture.canRetry()) capture.retry();
    }

    private void showSummary(LinearLayout page, LinearLayout header) {
        showHeader(header, getString(R.string.checklist_summary));
        addMessage(page);
        completion = action(page, R.string.checklist_completion, R.drawable.ui_clipboard, PRIMARY, 12, this::showStatuses);
        sessionActions(page);
        for (ChecklistCatalog.Section section : catalog.sections) {
            LinearLayout panel = ui.column();
            ui.disclosure(page, section.title(), getString(R.string.checklist_hide_group, section.title()), panel, 8);
            renderSection(panel, section, false);
        }
    }

    private void renderSection(LinearLayout card, ChecklistCatalog.Section section, boolean recordingAllowed) {
        LinearLayout content = card;
        if (section.gate() != null) {
            content = ui.column();
            renderGate(card, section.gate(), () -> session.hasData(section), false, content);
        }
        for (ChecklistCatalog.Group group : section.groups()) {
            LinearLayout body = content;
            if (group.collapsed()) {
                body = ui.column();
                ui.disclosure(content, getString(R.string.checklist_open_group, group.title()),
                    getString(R.string.checklist_hide_group, group.title()), body, 10, session.hasData(group.items()));
            } else if (!group.title().isEmpty()) ui.heading(content, group.title(), 19, 12);
            if (group.gate() != null) {
                LinearLayout details = ui.column();
                renderGate(body, group.gate(), () -> session.hasData(group.items()), group.binary(), details);
                body = details;
            }
            var screen = getResources().getConfiguration();
            boolean compact = group.compact() && screen.screenWidthDp >= 380 && screen.fontScale <= 1.1f;
            for (ChecklistCatalog.Item item : group.items()) renderField(body, item, recordingAllowed, compact);
        }
    }

    private void renderGate(LinearLayout parent, ChecklistCatalog.Gate gate, BooleanSupplier hasPreviousData,
                            boolean binary, LinearLayout details) {
        ui.heading(parent, gate.question(), 16, 10);
        RadioGroup choices = new RadioGroup(this);
        var screen = getResources().getConfiguration();
        boolean narrow = screen.screenWidthDp < 360 || screen.fontScale > 1.2f;
        choices.setOrientation(narrow ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        RadioButton yes = gateOption(choices, gate, R.string.checklist_yes);
        RadioButton no = gateOption(choices, gate, R.string.checklist_no);
        RadioButton unknown = gateOption(choices, gate, R.string.checklist_unspecified);
        Boolean initial = session.decision(gate);
        choices.check(initial == null ? unknown.getId() : initial ? yes.getId() : no.getId());
        ui.add(parent, choices, 6);
        TextView negative = ui.text(parent, gate.negative(), 14, false, R.color.ui_muted, 4);
        TextView hidden = ui.text(parent, getString(R.string.checklist_saved_hidden), 14, false, R.color.ui_muted, 4);
        ui.add(parent, details, 0);
        Runnable visibility = () -> {
            Boolean answer = session.decision(gate);
            boolean excluded = Boolean.FALSE.equals(answer);
            boolean hasData = hasPreviousData.getAsBoolean();
            boolean show = !excluded && (hasData || !binary && Boolean.TRUE.equals(answer));
            details.setVisibility(show ? View.VISIBLE : View.GONE);
            negative.setVisibility(excluded ? View.VISIBLE : View.GONE);
            hidden.setVisibility(excluded && hasData ? View.VISIBLE : View.GONE);
        };
        visibility.run();
        choices.setOnCheckedChangeListener((view, selected) -> {
            Boolean answer = selected == yes.getId() ? Boolean.TRUE : selected == no.getId() ? Boolean.FALSE : null;
            updateSession(session.withDecision(gate, answer));
            visibility.run();
        });
    }

    private RadioButton gateOption(RadioGroup choices, ChecklistCatalog.Gate gate, int title) {
        RadioButton button = new RadioButton(this);
        button.setText(title);
        button.setTextSize(14);
        button.setMinHeight(ui.dp(48));
        button.setContentDescription(gate.question() + " " + getString(title));
        button.setId(View.generateViewId());
        button.setSaveEnabled(false);
        ui.styleChoice(button);
        boolean stacked = choices.getOrientation() == RadioGroup.VERTICAL;
        RadioGroup.LayoutParams params = stacked ? new RadioGroup.LayoutParams(-1, -2)
            : new RadioGroup.LayoutParams(0, -2, title == R.string.checklist_unspecified ? 1.5f : 1);
        if (choices.getChildCount() > 0) {
            if (stacked) params.topMargin = ui.dp(4);
            else params.setMarginStart(ui.dp(4));
        }
        choices.addView(button, params);
        gateControls.add(button);
        return button;
    }

    private LinearLayout buttonRow(LinearLayout parent, int gap) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        ui.add(parent, row, gap);
        return row;
    }

    private void rowAction(LinearLayout row, int title, ScreenUi.Action style, Runnable callback) {
        Button button = action(row, title, 0, style, 0, callback);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 1) params.setMarginStart(ui.dp(8));
        button.setLayoutParams(params);
    }

    private void sessionActions(LinearLayout page) {
        action(page, R.string.session_save, R.drawable.ui_save, SECONDARY, 12, () -> move(() -> pick(SAVE)));
        action(page, R.string.checklist_menu, R.drawable.ui_back, QUIET, 8, () -> move(this::menu));
    }

    private void showStatuses() {
        if (fileBusy || pendingMove != null) return;
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = ui.column();
        list.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        scroll.addView(list);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.checklist_statuses)
            .setView(scroll).setNegativeButton(android.R.string.cancel, null).create();
        statusRows.clear();
        dialog.setOnDismissListener(ignored -> statusRows.clear());
        for (int i = 0; i < catalog.sections.size(); i++) {
            int index = i;
            Button row = ui.button(list, statusLabel(i), 0, SECONDARY, 8);
            statusRows.put(index, row);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                openBlock(index);
            });
        }
        dialog.show();
    }

    private String statusLabel(int index) {
        ChecklistCatalog.Section section = catalog.sections.get(index);
        ChecklistSession.Progress progress = session.progress(section);
        String status = Boolean.FALSE.equals(session.decision(section.gate())) ? section.gate().negative()
            : progress.total() == 0 ? getString(R.string.checklist_not_applicable)
            : getString(R.string.checklist_block_progress, progress.filled(), progress.total());
        return section.shortTitle() + "\n" + status;
    }

    private void addMessage(LinearLayout parent) {
        message = ui.text(parent, "", 15, false, R.color.ui_muted, 8);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private Button action(LinearLayout parent, int title, int icon, ScreenUi.Action role, int gap, Runnable run) {
        return action(parent, getString(title), icon, role, gap, run);
    }

    private Button action(LinearLayout parent, String label, int icon, ScreenUi.Action role, int gap, Runnable run) {
        Button button = ui.button(parent, label, icon, role, gap);
        fileControls.add(button);
        button.setOnClickListener(view -> {
            if (!fileBusy) run.run();
        });
        return button;
    }

    private void renderField(LinearLayout parent, ChecklistCatalog.Item item, boolean recordingAllowed, boolean inline) {
        String id = item.id();
        LinearLayout row = inline ? buttonRow(parent, 6) : null;
        TextView label = ui.heading(inline ? row : parent, item.title(), 16, inline ? 0 : 12);
        if (inline) {
            LinearLayout.LayoutParams labelSize = new LinearLayout.LayoutParams(ui.dp(106), -2);
            labelSize.setMarginEnd(ui.dp(8));
            label.setLayoutParams(labelSize);
        }
        if (item.question() || !item.hint().isEmpty()) {
            String help = item.question() ? item.prompt() : item.hint();
            ui.text(parent, help, 14, false, R.color.ui_muted, 4);
        }
        if (!inline) row = buttonRow(parent, 4);
        TextView excluded = ui.text(parent, getString(R.string.checklist_not_applicable), 14, true, R.color.ui_muted, 4);
        EditText field = ui.editor(1);
        field.setMaxLines(4);
        if (!inline) field.setHint(R.string.checklist_answer_hint);
        field.setId(View.generateViewId());
        field.setSaveEnabled(false);
        label.setLabelFor(field.getId());
        field.setText(session.answer(id).text());
        row.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        fileControls.add(field);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (!updatingEditor) updateSession(session.withAnswer(id, session.answer(id).withText(value.toString())));
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        Button record = null;
        if (recordingAllowed) {
            record = ui.button(row, "", R.drawable.ui_microphone, SECONDARY, 0);
            record.setOnClickListener(v -> record(id));
            record.setContentDescription(getString(R.string.checklist_record, item.title()));
            compact(record);
        }
        Button options = ui.button(row, "⋯", 0, QUIET, 0);
        options.setContentDescription(getString(R.string.checklist_field_options, item.title()));
        compact(options);
        fileControls.add(options);
        options.setOnClickListener(v -> {
            if (!fileBusy && capture.state() == ChecklistCapture.State.IDLE) fieldOptions(item, field);
        });
        fields.put(id, new FieldViews(field, record, excluded));
    }

    private void compact(Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48));
        params.setMarginStart(ui.dp(4));
        button.setLayoutParams(params);
        button.setGravity(android.view.Gravity.CENTER);
        button.setCompoundDrawablePadding(0);
    }

    private void fieldOptions(ChecklistCatalog.Item item, EditText field) {
        ChecklistSession.Answer answer = session.answer(item.id());
        String applicability = getString(answer.notApplicable()
            ? R.string.checklist_make_applicable : R.string.checklist_not_applicable);
        String[] actions = !answer.notApplicable() && field.length() != 0
            ? new String[]{applicability, getString(R.string.checklist_clear)} : new String[]{applicability};
        new AlertDialog.Builder(this).setTitle(item.title())
            .setItems(actions, (dialog, selected) -> {
                if (selected == 0) {
                    updateSession(session.withAnswer(item.id(), answer.withApplicability(!answer.notApplicable())));
                } else field.setText("");
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void updateSession(ChecklistSession updated) {
        if (updated != session) {
            session = updated;
            editsPending = true;
            main.removeCallbacks(autosave);
            main.postDelayed(autosave, EDIT_SAVE_DELAY_MS);
        }
        refresh();
    }

    private void refresh() {
        if (completion != null) {
            int amount = session.completion();
            String percent = amount < 0 ? getString(R.string.checklist_no_applicable)
                : getString(R.string.draft_percentage, amount);
            completion.setText(getString(R.string.checklist_completion, percent));
        }
        ChecklistCapture.State state = capture.state();
        for (Map.Entry<String, FieldViews> entry : fields.entrySet()) {
            String id = entry.getKey();
            FieldViews field = entry.getValue();
            boolean applicable = !session.answer(id).notApplicable();
            field.input().setEnabled(!fileBusy && applicable);
            field.notApplicable().setVisibility(applicable ? View.GONE : View.VISIBLE);
            if (field.record() == null) continue;
            boolean recording = state == ChecklistCapture.State.RECORDING && id.equals(recordingField);
            Button button = field.record();
            button.setEnabled(!fileBusy && applicable && (recording || state == ChecklistCapture.State.IDLE));
            if (recording != Boolean.TRUE.equals(button.getTag())) {
                ui.styleButton(button, recording ? R.drawable.ui_stop : R.drawable.ui_microphone, SECONDARY);
                button.setContentDescription(recording ? getString(R.string.main_stop)
                    : getString(R.string.checklist_record, catalog.item(id).title()));
                button.setTag(recording);
            }
        }
        for (RadioButton button : gateControls) button.setEnabled(!fileBusy && state == ChecklistCapture.State.IDLE);
        for (Map.Entry<Integer, Button> entry : statusRows.entrySet()) {
            String label = statusLabel(entry.getKey());
            if (!label.contentEquals(entry.getValue().getText())) entry.getValue().setText(label);
        }
        if (recovery != null) {
            recovery.setVisibility(state == ChecklistCapture.State.FAILED ? View.VISIBLE : View.GONE);
            retry.setVisibility(capture.canRetry() ? View.VISIBLE : View.GONE);
        }
        if (captureLabel != null) {
            ChecklistCatalog.Item item = catalog.item(recordingField);
            captureLabel.setVisibility(item != null && state != ChecklistCapture.State.IDLE ? View.VISIBLE : View.GONE);
            if (item != null) captureLabel.setText(getString(R.string.checklist_recording_field, item.title()));
        }
        String text = switch (state) {
            case RECOGNIZING -> getString(R.string.checklist_processing);
            case RECORDING -> getString(R.string.main_recording_timer, seconds / 60, seconds % 60);
            case FAILED -> getString(capture.canRetry() ? R.string.checklist_audio_failed : R.string.checklist_recording_failed);
            case IDLE -> notice != 0 ? getString(notice) : "";
        };
        if (autosaveFailed) {
            text = (text.isEmpty() ? "" : text + "\n") + getString(R.string.checklist_autosave_failed);
        }
        if (!text.contentEquals(message.getText())) message.setText(text);
        message.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void resumeSession() {
        showingSession = true;
        openedFromSummary = false;
        notice = 0;
        render();
    }

    private void openBlock(int index) {
        move(() -> navigate(catalog.sections.get(index).firstItemId(), false));
    }

    private void move(Runnable destination) {
        if (fileBusy || pendingMove != null) return;
        switch (capture.state()) {
            case RECORDING, RECOGNIZING -> {
                pendingMove = destination;
                capture.stop();
            }
            case FAILED -> {
                capture.discard();
                destination.run();
            }
            case IDLE -> destination.run();
        }
    }

    private void navigate(String id, boolean summary) {
        ChecklistSession updated = session.at(id, summary);
        if (!persist(updated)) {
            refresh();
            return;
        }
        openedFromSummary = !summary && (openedFromSummary || session.summary);
        session = updated;
        notice = 0;
        hideKeyboard();
        render();
    }

    private void menu() {
        if ((editsPending || autosaveFailed) && !persist(session)) {
            refresh();
            return;
        }
        showingSession = false;
        notice = 0;
        hideKeyboard();
        render();
    }

    @Override public void onBackPressed() {
        if (fileBusy) return;
        if (!showingSession) finish();
        else if (openedFromSummary && !session.summary) move(() -> navigate(session.itemId, true));
        else if (!session.summary && catalog.sectionIndex(session.itemId) > 0) {
            openBlock(catalog.sectionIndex(session.itemId) - 1);
        }
        else move(this::menu);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) getSystemService(InputMethodManager.class)
            .hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    private boolean persist(ChecklistSession value) {
        main.removeCallbacks(autosave);
        try {
            store.save(value);
            editsPending = false;
            autosaveFailed = false;
            return true;
        } catch (IOException | JSONException error) {
            Log.w("ChecklistActivity", "Could not save current checklist", error);
            autosaveFailed = true;
            return false;
        }
    }

    private void flushEdits() {
        if (session != null && (editsPending || autosaveFailed)) {
            persist(session);
            refresh();
        }
    }

    private void requestNew() {
        if (session == null || session.exported) {
            newSession();
            return;
        }
        String[] options = {getString(R.string.checklist_keep), getString(R.string.checklist_save_new),
            getString(R.string.checklist_delete)};
        new AlertDialog.Builder(this).setTitle(R.string.checklist_replace_title)
            .setItems(options, (dialog, choice) -> {
                switch (choice) {
                    case 0 -> resumeSession();
                    case 1 -> pick(SAVE_AND_NEW);
                    case 2 -> confirmDelete();
                }
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this).setMessage(R.string.checklist_delete_confirm)
            .setPositiveButton(R.string.checklist_delete_new, (dialog, choice) -> newSession())
            .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void newSession() { activate(ChecklistSession.start(catalog), 0); }

    private void activate(ChecklistSession next, int confirmation) {
        if (persist(next)) {
            session = next;
            resumeSession();
            notice = confirmation;
        }
        refresh();
    }

    private void pick(int request) {
        try {
            hideKeyboard();
            startActivityForResult(SessionFiles.picker(request == OPEN ? null : "preop-checklist.json"), request);
        } catch (android.content.ActivityNotFoundException error) {
            notice = request == OPEN ? R.string.session_open_failed : R.string.session_save_failed;
            refresh();
        }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null || data.getData() == null || catalog == null) return;
        if (request == OPEN) openFile(data.getData());
        else if (session != null && (request == SAVE || request == SAVE_AND_NEW)) {
            saveFile(data.getData(), request == SAVE_AND_NEW);
        }
    }

    private void openFile(Uri uri) {
        setFileBusy(true, R.string.session_reading);
        files.execute(() -> {
            try {
                SessionFiles.Document file = SessionFiles.read(this, uri);
                if (file.isChecklist()) {
                    ChecklistSession opened = file.checklist(catalog);
                    post(() -> {
                        setFileBusy(false, 0);
                        activate(opened, R.string.session_opened);
                    });
                } else {
                    Intent draft = DraftActivity.importedSession(this, file.conversation(this));
                    post(() -> {
                        setFileBusy(false, 0);
                        startActivity(draft);
                        finish();
                    });
                }
            } catch (Exception | LinkageError error) {
                fileFailure(R.string.session_open_failed, error);
            }
        });
    }

    private void saveFile(Uri uri, boolean startNew) {
        ChecklistSession saving = session;
        setFileBusy(true, R.string.session_writing);
        files.execute(() -> {
            try {
                SessionFiles.write(this, uri, saving.encode().toString(2));
                post(() -> {
                    session = saving.markExported();
                    persist(session);
                    setFileBusy(false, R.string.session_saved);
                    if (startNew) newSession();
                });
            } catch (Exception | LinkageError error) {
                fileFailure(R.string.session_save_failed, error);
            }
        });
    }

    private void fileFailure(int result, Throwable error) {
        Log.w("ChecklistActivity", "Could not access a session file", error);
        post(() -> setFileBusy(false, result));
    }

    private void post(Runnable action) {
        runOnUiThread(() -> {
            if (!isDestroyed() && !isFinishing()) action.run();
        });
    }

    private void setFileBusy(boolean busy, int status) {
        fileBusy = busy;
        notice = status;
        for (View control : fileControls) control.setEnabled(!busy);
        refresh();
    }

    private void record(String id) {
        if (fileBusy) return;
        if (capture.state() == ChecklistCapture.State.RECORDING) {
            if (id.equals(recordingField)) capture.stop();
        } else if (capture.state() == ChecklistCapture.State.IDLE) {
            recordingField = id;
            if (audio.needsPermission()) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC);
            } else startRecording();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != MIC || !fields.containsKey(recordingField) || !showingSession || session.summary) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startRecording();
        else {
            notice = R.string.checklist_mic_denied;
            refresh();
        }
    }

    private void startRecording() {
        notice = 0;
        seconds = 0;
        try {
            capture.start(recordingField);
        } catch (Exception | LinkageError error) {
            Log.w("ChecklistActivity", "Could not start recording", error);
            notice = error instanceof SecurityException ? R.string.checklist_mic_denied : R.string.checklist_recording_failed;
            refresh();
        }
    }

    @Override public void captureChanged() {
        boolean active = capture.state() == ChecklistCapture.State.RECORDING
            || capture.state() == ChecklistCapture.State.RECOGNIZING;
        if (active) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refresh();
    }

    @Override public void captureSeconds(int elapsed) {
        seconds = elapsed;
        refresh();
    }

    @Override public void captured(String id, String transcript) {
        ChecklistSession.Answer answer = session.answer(id).append(transcript);
        FieldViews field = fields.get(id);
        if (field != null) {
            updatingEditor = true;
            field.input().setText(answer.text());
            field.input().setSelection(field.input().length());
            updatingEditor = false;
        }
        updateSession(session.withAnswer(id, answer));
        captureChanged();
        if (pendingMove == null) flushEdits();
        else continueMove();
    }

    private void continueMove() {
        Runnable destination = pendingMove;
        pendingMove = null;
        if (destination != null) destination.run();
    }

    private void manualAfterFailure() {
        pendingMove = null;
        capture.discard();
        FieldViews field = fields.get(recordingField);
        if (field != null) {
            field.input().requestFocus();
            ui.scrollTo(field.input());
            getSystemService(InputMethodManager.class).showSoftInput(field.input(), InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void continueAfterFailure() {
        capture.discard();
        continueMove();
    }

    @Override protected void onPause() {
        flushEdits();
        super.onPause();
    }

    @Override protected void onStop() {
        capture.stop();
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean(RESUME, showingSession);
        state.putBoolean("from_summary", openedFromSummary);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(autosave);
        capture.close();
        files.shutdown();
        super.onDestroy();
    }
}
