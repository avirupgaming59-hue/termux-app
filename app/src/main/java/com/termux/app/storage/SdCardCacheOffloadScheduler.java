package com.termux.app.storage;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;

import java.util.concurrent.TimeUnit;

/** Schedules a low-priority cache offload pass roughly once per day. */
public final class SdCardCacheOffloadScheduler {
    public static final int JOB_ID = 8437;
    private static final long PERIOD_MILLIS = TimeUnit.HOURS.toMillis(24);
    private static final long FLEX_MILLIS = TimeUnit.HOURS.toMillis(6);

    private SdCardCacheOffloadScheduler() {}

    public static void scheduleIfReady(Context context) {
        Context app = context.getApplicationContext();
        JobScheduler scheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;

        String path = SdCardStorageManager.getWorkspacePath(app);
        boolean ready = path != null && SdCardStorageManager.verifyConfiguredWorkspace(app);
        if (!ready) {
            scheduler.cancel(JOB_ID);
            return;
        }

        for (JobInfo pending : scheduler.getAllPendingJobs()) {
            if (pending.getId() == JOB_ID) return;
        }

        JobInfo job = new JobInfo.Builder(JOB_ID,
                new ComponentName(app, SdCardCacheOffloadJobService.class))
            .setPersisted(true)
            .setPeriodic(PERIOD_MILLIS, FLEX_MILLIS)
            .setRequiresDeviceIdle(true)
            .build();
        scheduler.schedule(job);
    }

    public static void cancel(Context context) {
        JobScheduler scheduler = (JobScheduler) context.getApplicationContext()
            .getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) scheduler.cancel(JOB_ID);
    }
}
