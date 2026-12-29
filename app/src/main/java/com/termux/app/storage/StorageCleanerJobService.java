package com.termux.app.storage;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Runs cache-only cleanup once per scheduled interval while the user has enabled it. */
public final class StorageCleanerJobService extends JobService {
    private static final String TAG = "TermuxStorageCleaner";
    private ExecutorService executor;
    private Future<?> runningTask;

    @Override
    public synchronized boolean onStartJob(JobParameters parameters) {
        if (!StorageCleanerScheduler.isEnabled(this)) {
            StorageCleanerScheduler.scheduleIfEnabled(this);
            return false;
        }

        executor = Executors.newSingleThreadExecutor();
        runningTask = executor.submit(() -> {
            boolean retry = false;
            try {
                StorageCleanerManager.Result result = StorageCleanerManager.cleanKnownCaches(this);
                String summary = result.toSummary();
                StorageCleanerScheduler.recordRun(this, summary);
                Log.i(TAG, summary);
            } catch (Exception error) {
                StorageCleanerScheduler.recordRun(this,
                    "Cleanup stopped safely: " + error.getMessage());
                Log.e(TAG, "Cleanup stopped safely.", error);
                retry = true;
            } finally {
                synchronized (StorageCleanerJobService.this) {
                    if (executor != null) {
                        executor.shutdown();
                        executor = null;
                    }
                    runningTask = null;
                }
                jobFinished(parameters, retry);
            }
        });
        return true;
    }

    @Override
    public synchronized boolean onStopJob(JobParameters parameters) {
        if (runningTask != null) runningTask.cancel(true);
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        runningTask = null;
        return true;
    }
}
