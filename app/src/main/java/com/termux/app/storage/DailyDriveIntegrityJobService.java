package com.termux.app.storage;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Runs the daily Drive integrity comparison away from Android's main thread. */
public final class DailyDriveIntegrityJobService extends JobService {
    private static final String TAG = "DriveIntegrityJob";
    private ExecutorService executor;
    private Future<?> runningTask;

    @Override
    public synchronized boolean onStartJob(JobParameters parameters) {
        if (!DailyDriveIntegrityScheduler.isEnabled(this)) {
            DailyDriveIntegrityScheduler.scheduleIfReady(this);
            return false;
        }

        String workspacePath = SdCardStorageManager.getWorkspacePath(this);
        if (workspacePath == null || !SdCardStorageManager.verifyConfiguredWorkspace(this) ||
            DriveWorkspaceManager.getTreeUri(this) == null) {
            DailyDriveIntegrityScheduler.recordFailure(this,
                "Connect Google Drive and configure the local workspace.");
            return false;
        }

        executor = Executors.newSingleThreadExecutor();
        runningTask = executor.submit(() -> {
            boolean retry = false;
            try {
                DriveWorkspaceManager.IntegrityResult result =
                    DriveWorkspaceManager.backupMismatches(this, new File(workspacePath));
                DailyDriveIntegrityScheduler.recordSuccess(this, result);
                Log.i(TAG, "Daily Drive integrity scan completed. Checked " +
                    result.checkedFiles + " files; backed up " + result.backedUpFiles + ".");
            } catch (Exception error) {
                DailyDriveIntegrityScheduler.recordFailure(this, error.getMessage());
                Log.e(TAG, "Daily Drive integrity scan failed.", error);
                retry = true;
            } finally {
                synchronized (DailyDriveIntegrityJobService.this) {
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
