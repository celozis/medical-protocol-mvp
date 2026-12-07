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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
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

import static ru.medprotocol.probe.ScreenUi.Action.*;

public final class ChecklistActivity extends Activity implements ChecklistCapture.Listener {
    private static final String RESUME = "resume_checklist";
    private static final int OPEN = 1, SAVE = 2, SAVE_AND_NEW = 3, MIC = 4;
    private static final long EDIT_SAVE_DELAY_MS = 250;

    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable autosave = this::flushEdits;
    private final List<View> fileControls = new ArrayList<>();
    private final Map<String, Button> statusRows = new LinkedHashMap<>();
    private ScreenUi ui;
    private ChecklistCatalog catalog;
    private ChecklistStore store;
    private ChecklistSession session;
    private ChecklistAudio audio;
    private ChecklistCapture capture;
    private boolean showingSession, openedFromSummary, fileBusy, editsPending, autosaveFailed, updatingEditor;
    private Runnable pendingMove;
    private TextView message;
    private EditText editor;
    private Button record, completion, retry;
    private LinearLayout recovery;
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
        editor = null;
        record = completion = retry = null;
        recovery = null;
        LinearLayout page = ui.page();
        ui.back(page, this::onBackPressed);
        if (!showingSession) showMenu(page);
        else if (session.summary) showSummary(page);
        else showItem(page);
        refresh();
    }

    private void showMenu(LinearLayout page) {
        ui.heading(page, getString(R.string.checklist_title), 32, 12);
        addMessage(page);
        if (catalog == null) return;
        if (session != null) {
            action(page, R.string.checklist_resume, R.drawable.ui_arrow, PRIMARY, 16, this::resumeSession);
        }
        action(page, R.string.checklist_new, R.drawable.ui_clipboard, session == null ? PRIMARY : SECONDARY,
            12, this::requestNew);
        action(page, R.string.session_open, R.drawable.ui_folder, SECONDARY, 8, () -> pick(OPEN));
    }

    private void showItem(LinearLayout page) {
        String id = session.itemId;
        int index = catalog.indexOf(id);
        ChecklistCatalog.Item item = catalog.items.get(index);
        ui.text(page, getString(R.string.checklist_position, index + 1, catalog.items.size()),
            14, true, R.color.ui_primary, 10);
        LinearLayout card = ui.card(page, 8);
        ui.heading(card, item.title(), 25, 0);
        ui.text(card, getString(item.question() ? R.string.checklist_patient_question : R.string.checklist_clinician_entry),
            14, true, R.color.ui_muted, 8);
        ui.text(card, item.prompt(), 16, false, R.color.ui_ink, 4);
        if (!item.hint().isEmpty()) ui.text(card, item.hint(), 14, false, R.color.ui_muted, 8);
        TextView label = ui.heading(card, getString(R.string.checklist_answer), 16, 16);
        editor = answerEditor(card, id, label);
        addMessage(card);
        record = action(card, R.string.checklist_record, R.drawable.ui_microphone, SECONDARY, 8, this::record);
        recovery = ui.column();
        ui.add(card, recovery, 0);
        retry = action(recovery, R.string.checklist_retry, R.drawable.ui_microphone, PRIMARY, 8, this::retryCapture);
        action(recovery, R.string.checklist_manual, R.drawable.ui_edit, SECONDARY, 8, this::manualAfterFailure);
        action(recovery, R.string.checklist_continue_empty, R.drawable.ui_arrow, QUIET, 8, this::continueAfterFailure);
        action(card, R.string.checklist_clear, 0, QUIET, 8, () -> editor.setText(""));
        applicability(card, id);
        if (index + 1 < catalog.items.size()) {
            action(page, R.string.checklist_next, R.drawable.ui_arrow, PRIMARY, 12,
                () -> openItem(catalog.items.get(index + 1).id()));
        }
        action(page, R.string.checklist_finish, R.drawable.ui_clipboard, SECONDARY, 8,
            () -> move(() -> navigate(session.itemId, true)));
        if (index > 0) {
            action(page, R.string.checklist_previous, R.drawable.ui_back, QUIET, 8,
                () -> openItem(catalog.items.get(index - 1).id()));
        }
        action(page, R.string.checklist_statuses, R.drawable.ui_clipboard, QUIET, 8, this::showStatuses);
        if (openedFromSummary) {
            action(page, R.string.checklist_summary, R.drawable.ui_back, QUIET, 8,
                () -> move(() -> navigate(session.itemId, true)));
        }
        sessionActions(page);
    }

    private void retryCapture() {
        if (capture.state() == ChecklistCapture.State.FAILED && capture.canRetry()) capture.retry();
    }

    private void showSummary(LinearLayout page) {
        ui.heading(page, getString(R.string.checklist_summary), 32, 12);
        addMessage(page);
        completion = action(page, R.string.checklist_completion, R.drawable.ui_clipboard, PRIMARY, 12, this::showStatuses);
        ui.text(page, getString(R.string.checklist_completion_hint), 14, false, R.color.ui_muted, 4);
        sessionActions(page);
        for (ChecklistCatalog.Section section : catalog.sections) {
            LinearLayout card = ui.card(page, 16);
            ui.heading(card, section.title(), 22, 0);
            for (ChecklistCatalog.Item item : section.items()) {
                TextView label = ui.heading(card, item.title(), 16, 16);
                if (item.question()) ui.text(card, item.prompt(), 16, false, R.color.ui_ink, 4);
                if (!item.hint().isEmpty()) ui.text(card, item.hint(), 14, false, R.color.ui_muted, 4);
                answerEditor(card, item.id(), label);
                applicability(card, item.id());
            }
        }
    }

    private void sessionActions(LinearLayout page) {
        action(page, R.string.session_save, R.drawable.ui_save, SECONDARY, 8, () -> move(() -> pick(SAVE)));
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
        for (ChecklistCatalog.Section section : catalog.sections) {
            ui.heading(list, section.title(), 18, 12);
            for (ChecklistCatalog.Item item : section.items()) {
                Button row = ui.button(list, statusLabel(item), 0, SECONDARY, 8);
                statusRows.put(item.id(), row);
                row.setOnClickListener(v -> {
                    dialog.dismiss();
                    openItem(item.id());
                });
            }
        }
        dialog.show();
    }

    private String statusLabel(ChecklistCatalog.Item item) {
        return item.title() + "\n" + getString(session.answer(item.id()).status());
    }

    private void addMessage(LinearLayout parent) {
        message = ui.text(parent, "", 15, false, R.color.ui_muted, 8);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private Button action(LinearLayout parent, int title, int icon, ScreenUi.Action role, int gap, Runnable run) {
        Button button = ui.button(parent, getString(title), icon, role, gap);
        fileControls.add(button);
        button.setOnClickListener(view -> {
            if (!fileBusy) run.run();
        });
        return button;
    }

    private EditText answerEditor(LinearLayout parent, String id, TextView label) {
        EditText field = ui.editor(2);
        field.setHint(R.string.checklist_answer_hint);
        field.setId(View.generateViewId());
        field.setSaveEnabled(false);
        label.setLabelFor(field.getId());
        field.setText(session.answer(id).text());
        ui.add(parent, field, 8);
        fileControls.add(field);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (!updatingEditor) updateAnswer(id, session.answer(id).withText(value.toString()));
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        return field;
    }

    private void applicability(LinearLayout parent, String id) {
        CheckBox mark = new CheckBox(this);
        mark.setText(R.string.checklist_not_applicable);
        mark.setTextColor(ui.color(R.color.ui_ink));
        mark.setTextSize(16);
        mark.setMinHeight(ui.dp(48));
        mark.setChecked(session.answer(id).notApplicable());
        mark.setOnCheckedChangeListener((view, checked) ->
            updateAnswer(id, session.answer(id).withApplicability(checked)));
        ui.add(parent, mark, 4);
        fileControls.add(mark);
    }

    private void updateAnswer(String id, ChecklistSession.Answer answer) {
        ChecklistSession updated = session.withAnswer(id, answer);
        if (updated != session) {
            session = updated;
            editsPending = true;
            main.removeCallbacks(autosave);
            main.postDelayed(autosave, EDIT_SAVE_DELAY_MS);
            Button row = statusRows.get(id);
            if (row != null) row.setText(statusLabel(catalog.items.get(catalog.indexOf(id))));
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
        if (record != null) {
            boolean recording = state == ChecklistCapture.State.RECORDING;
            record.setEnabled(!fileBusy && (recording || state == ChecklistCapture.State.IDLE));
            record.setText(recording ? R.string.main_stop : R.string.checklist_record);
            if (recording != (record.getTag() == ChecklistCapture.State.RECORDING)) {
                ui.styleButton(record, recording ? R.drawable.ui_stop : R.drawable.ui_microphone,
                    recording ? DANGER : SECONDARY);
                record.setTag(state);
            }
            recovery.setVisibility(state == ChecklistCapture.State.FAILED ? View.VISIBLE : View.GONE);
            retry.setVisibility(capture.canRetry() ? View.VISIBLE : View.GONE);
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

    private void openItem(String id) { move(() -> navigate(id, false)); }

    private void move(Runnable destination) {
        if (fileBusy || pendingMove != null) return;
        switch (capture.state()) {
            case RECORDING, RECOGNIZING -> {
                pendingMove = destination;
                capture.stop();
                ui.scrollTo(message);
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

    private void record() {
        if (capture.state() == ChecklistCapture.State.RECORDING) {
            capture.stop();
        } else if (capture.state() == ChecklistCapture.State.IDLE) {
            if (audio.needsPermission()) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC);
            } else startRecording();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != MIC || !showingSession || session.summary) return;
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
            capture.start(session.itemId);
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
        if (capture.state() == ChecklistCapture.State.FAILED) ui.scrollTo(message);
    }

    @Override public void captureSeconds(int elapsed) {
        seconds = elapsed;
        refresh();
    }

    @Override public void captured(String id, String transcript) {
        ChecklistSession.Answer answer = session.answer(id).append(transcript);
        updateAnswer(id, answer);
        updatingEditor = true;
        editor.setText(answer.text());
        editor.setSelection(editor.length());
        updatingEditor = false;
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
        editor.requestFocus();
        getSystemService(InputMethodManager.class).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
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
