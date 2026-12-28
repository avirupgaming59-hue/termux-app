package com.termux.app.storage;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Uploads and verifies one full workspace snapshot during the weekly scheduled job. */
public final class WeeklyDriveBackupJobService extends JobService {
    private static final String TAG = "WeeklyDriveBackupJob";
    private ExecutorService executor;
    private Future<?> runningTask;

    @Override
    public synchronized boolean onStartJob(JobParameters parameters) {
        if (!WeeklyDriveBackupScheduler.isEnabled(this)) {
            WeeklyDriveBackupScheduler.scheduleIfReady(this);
            return false;
        }

        String workspacePath = SdCardStorageManager.getWorkspacePath(this);
        if (workspacePath == null || !SdCardStorageManager.verifyConfiguredWorkspace(this) ||
            DriveWorkspaceManager.getTreeUri(this) == null) {
            WeeklyDriveBackupScheduler.recordFailure(this,
                "Connect Google Drive and configure the local workspace.");
            WeeklyDriveBackupScheduler.scheduleIfReady(this);
            return false;
        }

        executor = Executors.newSingleThreadExecutor();
        runningTask = executor.submit(() -> {
            boolean retry = false;
            try {
                String snapshotName = DriveWorkspaceManager.backup(this, new File(workspacePath));
                WeeklyDriveBackupScheduler.recordSuccess(this, snapshotName);
                Log.i(TAG, "Weekly full Drive backup completed: " + snapshotName);
            } catch (Exception error) {
                WeeklyDriveBackupScheduler.recordFailure(this, error.getMessage());
                Log.e(TAG, "Weekly full Drive backup failed.", error);
                retry = true;
            } finally {
                synchronized (WeeklyDriveBackupJobService.this) {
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
