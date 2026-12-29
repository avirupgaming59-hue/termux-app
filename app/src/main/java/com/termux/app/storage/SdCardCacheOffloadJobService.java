package com.termux.app.storage;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Performs one verified cache-only transfer when Android considers the device idle. */
public final class SdCardCacheOffloadJobService extends JobService {
    private static final String TAG = "TermuxSdCacheOffload";
    private ExecutorService executor;
    private Future<?> runningTask;

    @Override
    public synchronized boolean onStartJob(JobParameters parameters) {
        if (!SdCardStorageManager.verifyConfiguredWorkspace(this)) {
            SdCardCacheOffloadScheduler.cancel(this);
            return false;
        }

        executor = Executors.newSingleThreadExecutor();
        runningTask = executor.submit(() -> {
            boolean retry = false;
            try {
                SdCardCacheOffloadManager.Result result =
                    SdCardCacheOffloadManager.offloadOldCaches(this);
                Log.i(TAG, "Moved " + result.files + " cache files (" + result.bytes +
                    " bytes) to the SD workspace.");
            } catch (Exception error) {
                Log.e(TAG, "SD cache offload failed; Android may retry the job.", error);
                retry = true;
            } finally {
                synchronized (SdCardCacheOffloadJobService.this) {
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
