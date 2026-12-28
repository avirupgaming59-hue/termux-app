package com.termux.app.storage;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Schedules a complete, verified Google Drive workspace backup every seven days. */
public final class WeeklyDriveBackupScheduler {
    private static final String PREFS = "termux_weekly_drive_backup";
    private static final String LEGACY_PREFS = "termux_drive_integrity";
    private static final String KEY_ENABLED = "weekly_enabled";
    private static final String KEY_LAST_SUCCESS = "last_success_epoch";
    private static final String KEY_LAST_ATTEMPT = "last_attempt_epoch";
    private static final String KEY_SNAPSHOT = "last_snapshot_name";
    private static final String KEY_ERROR = "last_error";

    // Cancel jobs created by the former 24-hour integrity scanner after upgrading.
    static final int LEGACY_DAILY_JOB_ID = 8417;
    static final int LEGACY_INITIAL_JOB_ID = 8418;
    static final int WEEKLY_JOB_ID = 8427;
    static final long PERIOD_MILLIS = TimeUnit.DAYS.toMillis(7);

    private WeeklyDriveBackupScheduler() {}

    public static boolean isEnabled(Context context) {
        SharedPreferences current = preferences(context);
        if (current.contains(KEY_ENABLED)) return current.getBoolean(KEY_ENABLED, true);

        // Preserve the user's previous on/off choice while replacing the daily scanner.
        SharedPreferences legacy = context.getApplicationContext()
            .getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE);
        boolean enabled = legacy.getBoolean("daily_enabled", true);
        current.edit().putBoolean(KEY_ENABLED, enabled).apply();
        return enabled;
    }

    public static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        scheduleIfReady(context);
    }

    /** Called on app startup and whenever the Drive or local workspace is configured. */
    public static void scheduleIfReady(Context context) {
        Context app = context.getApplicationContext();
        JobScheduler scheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            recordFailure(app, "Android JobScheduler is unavailable.");
            return;
        }

        // Remove both persisted jobs from the old daily integrity-check implementation.
        scheduler.cancel(LEGACY_DAILY_JOB_ID);
        scheduler.cancel(LEGACY_INITIAL_JOB_ID);

        boolean ready = isEnabled(app) &&
            DriveWorkspaceManager.getTreeUri(app) != null &&
            SdCardStorageManager.getWorkspacePath(app) != null &&
            SdCardStorageManager.verifyConfiguredWorkspace(app);

        if (!ready) {
            scheduler.cancel(WEEKLY_JOB_ID);
            return;
        }

        if (!hasPendingJob(scheduler, WEEKLY_JOB_ID)) {
            JobInfo job = new JobInfo.Builder(WEEKLY_JOB_ID,
                    new ComponentName(app, WeeklyDriveBackupJobService.class))
                .setPersisted(true)
                .setPeriodic(PERIOD_MILLIS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(15), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                recordFailure(app, "Android could not schedule the weekly Drive backup.");
            }
        }
    }

    public static boolean isScheduled(Context context) {
        JobScheduler scheduler = (JobScheduler) context.getApplicationContext()
            .getSystemService(Context.JOB_SCHEDULER_SERVICE);
        return scheduler != null && hasPendingJob(scheduler, WEEKLY_JOB_ID);
    }

    private static boolean hasPendingJob(JobScheduler scheduler, int jobId) {
        for (JobInfo pending : scheduler.getAllPendingJobs()) {
            if (pending.getId() == jobId) return true;
        }
        return false;
    }

    static void recordSuccess(Context context, String snapshotName) {
        long now = System.currentTimeMillis();
        preferences(context).edit()
            .putLong(KEY_LAST_SUCCESS, now)
            .putLong(KEY_LAST_ATTEMPT, now)
            .putString(KEY_SNAPSHOT, snapshotName == null ? "" : snapshotName)
            .remove(KEY_ERROR)
            .apply();
    }

    static void recordFailure(Context context, String message) {
        String safe = message == null || message.trim().isEmpty()
            ? "Unknown weekly Drive backup error." : message.trim();
        if (safe.length() > 240) safe = safe.substring(0, 240);
        preferences(context).edit()
            .putLong(KEY_LAST_ATTEMPT, System.currentTimeMillis())
            .putString(KEY_ERROR, safe)
            .apply();
    }

    public static String getLastRunSummary(Context context) {
        SharedPreferences prefs = preferences(context);
        long lastSuccess = prefs.getLong(KEY_LAST_SUCCESS, 0L);
        long lastAttempt = prefs.getLong(KEY_LAST_ATTEMPT, 0L);
        String error = prefs.getString(KEY_ERROR, null);

        if (error != null && lastAttempt > lastSuccess) {
            if (lastSuccess == 0L) return "Weekly backup failed: " + error;
            String previousDate = formatDate(lastSuccess);
            String snapshot = prefs.getString(KEY_SNAPSHOT, "");
            return "Latest weekly backup attempt failed. Last successful backup (" +
                previousDate + "): " + snapshot + ". " + error;
        }

        if (lastSuccess == 0L)
            return "Weekly automatic backup is waiting for its first run.";

        String snapshot = prefs.getString(KEY_SNAPSHOT, "");
        return "Last weekly backup (" + formatDate(lastSuccess) + "): " + snapshot;
    }

    private static String formatDate(long epochMillis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(new Date(epochMillis));
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
