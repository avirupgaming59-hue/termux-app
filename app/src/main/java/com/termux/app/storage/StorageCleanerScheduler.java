package com.termux.app.storage;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.concurrent.TimeUnit;

/** User-controlled daily storage cleanup schedule. Disabled by default. */
public final class StorageCleanerScheduler {
    public static final int JOB_ID = 8447;
    private static final int LEGACY_CACHE_OFFLOAD_JOB_ID = 8437;
    private static final String PREFS = "termux_storage_cleaner";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_LAST_RUN = "last_run";
    private static final String KEY_LAST_SUMMARY = "last_summary";
    private static final long PERIOD_MILLIS = TimeUnit.HOURS.toMillis(24);
    private static final long FLEX_MILLIS = TimeUnit.HOURS.toMillis(6);

    private StorageCleanerScheduler() {}

    public static boolean isEnabled(Context context) {
        return preferences(context).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        scheduleIfEnabled(context);
        AdaptiveStorageEngine.schedule(context);
    }

    /** Called at app startup and after the user changes the toggle. */
    public static void scheduleIfEnabled(Context context) {
        Context app = context.getApplicationContext();
        JobScheduler scheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;

        // Retire the former cache mover: this build must never transfer caches between volumes.
        scheduler.cancel(LEGACY_CACHE_OFFLOAD_JOB_ID);

        if (!isEnabled(app)) {
            scheduler.cancel(JOB_ID);
            return;
        }

        for (JobInfo pending : scheduler.getAllPendingJobs()) {
            if (pending.getId() == JOB_ID) return;
        }

        JobInfo.Builder builder = new JobInfo.Builder(JOB_ID,
                new ComponentName(app, StorageCleanerJobService.class))
            .setPersisted(true);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setPeriodic(PERIOD_MILLIS, FLEX_MILLIS);
        } else {
            builder.setPeriodic(PERIOD_MILLIS);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            builder.setRequiresDeviceIdle(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            builder.setRequiresBatteryNotLow(true);

        scheduler.schedule(builder.build());
    }

    public static void recordRun(Context context, String summary) {
        preferences(context).edit()
            .putLong(KEY_LAST_RUN, System.currentTimeMillis())
            .putString(KEY_LAST_SUMMARY, summary == null ? "" : summary)
            .apply();
    }

    public static long getLastRun(Context context) {
        return preferences(context).getLong(KEY_LAST_RUN, 0L);
    }

    public static String getLastSummary(Context context) {
        return preferences(context).getString(KEY_LAST_SUMMARY, "No cleanup scan has run yet.");
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
