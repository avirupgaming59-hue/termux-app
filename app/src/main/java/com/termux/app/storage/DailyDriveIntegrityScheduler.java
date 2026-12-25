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

/** Schedules and records a persisted daily Drive/local workspace integrity scan. */
public final class DailyDriveIntegrityScheduler {
    private static final String PREFS = "termux_drive_integrity";
    private static final String KEY_ENABLED = "daily_enabled";
    private static final String KEY_LAST_RUN = "last_run_epoch";
    private static final String KEY_CHECKED = "last_checked_files";
    private static final String KEY_BACKED_UP = "last_backed_up_files";
    private static final String KEY_SNAPSHOT = "last_snapshot_name";
    private static final String KEY_BASELINE = "last_was_baseline";
    private static final String KEY_ERROR = "last_error";

    static final int PERIODIC_JOB_ID = 8417;
    static final int INITIAL_JOB_ID = 8418;
    static final long PERIOD_MILLIS = TimeUnit.HOURS.toMillis(24);

    private DailyDriveIntegrityScheduler() {}

    public static boolean isEnabled(Context context) {
        return preferences(context).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        scheduleIfReady(context);
    }

    /** Called on app startup and whenever either the Drive or local workspace is configured. */
    public static void scheduleIfReady(Context context) {
        Context app = context.getApplicationContext();
        JobScheduler scheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            recordFailure(app, "Android JobScheduler is unavailable.");
            return;
        }

        boolean ready = isEnabled(app) &&
            DriveWorkspaceManager.getTreeUri(app) != null &&
            SdCardStorageManager.getWorkspacePath(app) != null &&
            SdCardStorageManager.verifyConfiguredWorkspace(app);

        if (!ready) {
            scheduler.cancel(PERIODIC_JOB_ID);
            scheduler.cancel(INITIAL_JOB_ID);
            return;
        }

        boolean periodicExists = hasPendingJob(scheduler, PERIODIC_JOB_ID);
        if (!periodicExists) {
            JobInfo job = new JobInfo.Builder(PERIODIC_JOB_ID,
                    new ComponentName(app, DailyDriveIntegrityJobService.class))
                .setPersisted(true)
                .setPeriodic(PERIOD_MILLIS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(15), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                recordFailure(app, "Android could not schedule the daily integrity scan.");
                return;
            }
        }

        // Make the first baseline/comparison happen soon after both storage locations
        // are configured. Do not reset the 24-hour timer every time the app is opened.
        if (preferences(app).getLong(KEY_LAST_RUN, 0L) == 0L &&
            !hasPendingJob(scheduler, INITIAL_JOB_ID)) {
            JobInfo initial = new JobInfo.Builder(INITIAL_JOB_ID,
                    new ComponentName(app, DailyDriveIntegrityJobService.class))
                .setPersisted(true)
                .setMinimumLatency(0L)
                .setOverrideDeadline(TimeUnit.HOURS.toMillis(2))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(15), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
            if (scheduler.schedule(initial) != JobScheduler.RESULT_SUCCESS)
                recordFailure(app, "The first integrity scan could not be queued.");
        }
    }

    public static boolean isScheduled(Context context) {
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        return scheduler != null && hasPendingJob(scheduler, PERIODIC_JOB_ID);
    }

    private static boolean hasPendingJob(JobScheduler scheduler, int jobId) {
        for (JobInfo pending : scheduler.getAllPendingJobs()) {
            if (pending.getId() == jobId) return true;
        }
        return false;
    }

    static void recordSuccess(Context context, DriveWorkspaceManager.IntegrityResult result) {
        preferences(context).edit()
            .putLong(KEY_LAST_RUN, System.currentTimeMillis())
            .putInt(KEY_CHECKED, result.checkedFiles)
            .putInt(KEY_BACKED_UP, result.backedUpFiles)
            .putString(KEY_SNAPSHOT, result.snapshotName)
            .putBoolean(KEY_BASELINE, result.initialBaseline)
            .remove(KEY_ERROR)
            .apply();
    }

    static void recordFailure(Context context, String message) {
        String safe = message == null || message.trim().isEmpty()
            ? "Unknown Drive integrity scan error." : message.trim();
        if (safe.length() > 240) safe = safe.substring(0, 240);
        preferences(context).edit()
            .putLong(KEY_LAST_RUN, System.currentTimeMillis())
            .putString(KEY_ERROR, safe)
            .apply();
    }

    public static String getLastRunSummary(Context context) {
        SharedPreferences prefs = preferences(context);
        long lastRun = prefs.getLong(KEY_LAST_RUN, 0L);
        if (lastRun == 0L) return "Daily integrity scan is waiting for its first run.";

        String date = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(new Date(lastRun));
        String error = prefs.getString(KEY_ERROR, null);
        if (error != null) return "Last scan failed (" + date + "): " + error;

        int checked = prefs.getInt(KEY_CHECKED, 0);
        int backedUp = prefs.getInt(KEY_BACKED_UP, 0);
        boolean baseline = prefs.getBoolean(KEY_BASELINE, false);
        if (baseline)
            return "Initial baseline saved (" + date + "). Files checked and backed up: " + backedUp;
        if (backedUp == 0)
            return "Last scan (" + date + "): " + checked + " files checked; no mismatches found.";
        return "Last scan (" + date + "): " + checked + " files checked; " +
            backedUp + " mismatched files backed up.";
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
