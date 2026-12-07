package ru.medprotocol.probe;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

public final class ProtocolApplication extends Application implements Application.ActivityLifecycleCallbacks {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable clearModel = () -> DraftModelRuntime.clear(this);
    private int visibleActivities;
    private boolean hasStartedActivity;
    ChecklistAudio checklistAudio = ChecklistAudio.local(this);
    ChecklistStore checklistStore;

    @Override public void onCreate() {
        super.onCreate();
        checklistStore = new ChecklistStore(new File(getFilesDir(), "current-preop-checklist.json"));
        if (TrialModels.enabled(this)) registerActivityLifecycleCallbacks(this);
    }

    @Override public void onActivityStarted(Activity activity) {
        hasStartedActivity = true;
        visibleActivities++;
        main.removeCallbacks(clearModel);
    }

    @Override public void onActivityStopped(Activity activity) {
        if (--visibleActivities == 0) main.postDelayed(clearModel, 250);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Before the first screen, the process may be running instrumentation with no UI lifecycle.
        if (hasStartedActivity && level >= TRIM_MEMORY_RUNNING_LOW) clearModel.run();
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityResumed(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
