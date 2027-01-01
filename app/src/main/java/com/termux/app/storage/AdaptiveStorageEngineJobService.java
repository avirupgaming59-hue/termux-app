package com.termux.app.storage;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Runs the one-shot adaptive cache audit only after an explicit local activity signal. */
public final class AdaptiveStorageEngineJobService extends JobService {
    private static final String TAG = "TermuxAdaptiveStorage";
    private ExecutorService executor;
    private Future<?> runningTask;

    @Override
    public synchronized boolean onStartJob(JobParameters parameters) {
        if (!SdCardStorageManager.verifyConfiguredWorkspace(this)) return false;

        executor = Executors.newSingleThreadExecutor();
        runningTask = executor.submit(() -> {
            try {
                AdaptiveStorageEngine.Result result =
                    AdaptiveStorageEngine.offloadInactiveCaches(this);
                Log.i(TAG, result.toSummary());
            } catch (Exception error) {
                Log.w(TAG, "Adaptive cache audit stopped safely; no unverified cache was removed.", error);
            } finally {
                AdaptiveStorageEngine.recordCompleted(this);
                synchronized (AdaptiveStorageEngineJobService.this) {
                    if (executor != null) {
                        executor.shutdown();
                        executor = null;
                    }
                    runningTask = null;
                }
                jobFinished(parameters, false);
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
