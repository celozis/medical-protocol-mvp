package ru.medprotocol.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;

import java.io.IOException;
import java.util.function.Consumer;

import org.json.JSONException;

final class TrialModels {
    private static final String PACKAGE = "ru.medprotocol.probe.modeltrial";
    private static final String LFM = "lfm3-1.7b";
    private static final String QWEN = "qwen2.5-3b";
    private static final String PREFERENCES = "draft_model";
    private static final String MODEL_ID = "model_id";

    private TrialModels() {}

    static boolean enabled(Context context) { return PACKAGE.equals(context.getPackageName()); }

    static String selected(Context context) {
        if (!enabled(context)) return null;
        String saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(MODEL_ID, LFM);
        return QWEN.equals(saved) ? QWEN : LFM;
    }

    static String displayName(String id) {
        return switch (id) {
            case LFM -> "LFM3-1.7B";
            case QWEN -> "Qwen2.5-3B";
            default -> id;
        };
    }

    static String choiceLabel(Context context) {
        return context.getString(R.string.trial_model_choice, displayName(selected(context)));
    }

    private static String optionLabel(Activity activity, String id) {
        try {
            return activity.getString(new QwenModel(activity, id).isReady()
                ? R.string.trial_model_installed : R.string.trial_model_missing, displayName(id));
        } catch (IOException | JSONException error) {
            return activity.getString(R.string.trial_model_missing, displayName(id));
        }
    }

    static void choose(Activity activity, Consumer<String> changed) {
        String[] ids = {LFM, QWEN};
        String[] labels = {optionLabel(activity, LFM), optionLabel(activity, QWEN)};
        String current = selected(activity);
        new AlertDialog.Builder(activity)
            .setTitle(R.string.trial_model_title)
            .setSingleChoiceItems(labels, QWEN.equals(current) ? 1 : 0, (dialog, index) -> {
                dialog.dismiss();
                String id = ids[index];
                if (id.equals(current)) return;
                DraftModelRuntime.clear(activity);
                activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(MODEL_ID, id).apply();
                changed.accept(id);
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    static boolean canGenerate(Activity activity, String id) {
        if (!enabled(activity)) return true;
        try {
            QwenModel model = new QwenModel(activity, id);
            if (model.isReady()) return true;
            new AlertDialog.Builder(activity)
                .setTitle(R.string.trial_model_title)
                .setMessage(activity.getString(R.string.qwen_select_model, model.filename()))
                .setPositiveButton(R.string.qwen_import, (dialog, button) ->
                    activity.startActivity(new Intent(activity, QwenActivity.class)
                        .putExtra(QwenActivity.IMPORT_MODEL, true)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        } catch (IOException | JSONException error) {
            new AlertDialog.Builder(activity).setMessage(error.getMessage()).setPositiveButton(android.R.string.ok, null).show();
        }
        return false;
    }
}
