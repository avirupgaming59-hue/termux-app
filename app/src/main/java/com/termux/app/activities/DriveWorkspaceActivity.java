package com.termux.app.activities;

import android.content.Intent;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;

import com.termux.R;
import com.termux.app.storage.DriveWorkspaceManager;
import com.termux.app.storage.WeeklyDriveBackupScheduler;
import com.termux.app.storage.SdCardStorageManager;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Connect a Drive folder and create/restore workspace snapshots using Android's document provider. */
public class DriveWorkspaceActivity extends AppCompatActivity {
    private static final int REQUEST_DRIVE_FOLDER = 7501;
    private static final ExecutorService STATUS_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.atomic.AtomicInteger statusGeneration =
        new java.util.concurrent.atomic.AtomicInteger();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TextView status;
    private CheckBox weeklyBackup;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setTitle(R.string.drive_workspace_title);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content);

        TextView intro = new TextView(this);
        intro.setText(R.string.drive_workspace_notice);
        content.addView(intro, params());
        status = new TextView(this);
        status.setPadding(0, dp(14), 0, dp(14));
        content.addView(status, params());

        weeklyBackup = new CheckBox(this);
        weeklyBackup.setText(R.string.drive_workspace_weekly_backup);
        weeklyBackup.setChecked(WeeklyDriveBackupScheduler.isEnabled(this));
        weeklyBackup.setOnCheckedChangeListener((button, enabled) -> {
            Context appContext = getApplicationContext();
            STATUS_EXECUTOR.execute(() ->
                WeeklyDriveBackupScheduler.setEnabled(appContext, enabled));
            refreshStatus();
        });
        content.addView(weeklyBackup, params());

        addButton(content, R.string.drive_workspace_connect, this::chooseFolder);
        addButton(content, R.string.drive_workspace_backup, this::backup);
        addButton(content, R.string.drive_workspace_restore, this::listBackups);
        addButton(content, R.string.drive_workspace_local_settings, () ->
            startActivity(new Intent(this, SdCardStorageActivity.class)));
        addButton(content, R.string.drive_workspace_disconnect, this::confirmDisconnect);
        setContentView(scroll);
        // The persisted job is restored at application startup and updated on configuration changes.
        refreshStatus();
    }

    private void chooseFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent, REQUEST_DRIVE_FOLDER); }
        catch (RuntimeException error) {
            Toast.makeText(this, R.string.drive_workspace_picker_error, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_DRIVE_FOLDER || resultCode != RESULT_OK ||
            data == null || data.getData() == null) return;

        Uri selectedFolder = data.getData();
        int grantedFlags = data.getFlags();
        Context appContext = getApplicationContext();
        WeakReference<DriveWorkspaceActivity> activityReference = new WeakReference<>(this);
        STATUS_EXECUTOR.execute(() -> {
            try {
                DriveWorkspaceManager.connect(appContext, selectedFolder, grantedFlags);
                MAIN_HANDLER.post(() -> {
                    DriveWorkspaceActivity activity = activityReference.get();
                    if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
                    activity.refreshStatus();
                    Toast.makeText(activity, R.string.drive_workspace_connected, Toast.LENGTH_LONG).show();
                });
            } catch (Exception error) {
                MAIN_HANDLER.post(() -> {
                    DriveWorkspaceActivity activity = activityReference.get();
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed())
                        activity.showError(error);
                });
            }
        });
    }

    private void backup() {
        String path = SdCardStorageManager.getWorkspacePath(this);
        if (path == null || !SdCardStorageManager.verifyConfiguredWorkspace(this)) {
            Toast.makeText(this, R.string.drive_workspace_no_local_workspace, Toast.LENGTH_LONG).show();
            return;
        }
        status.setText(R.string.drive_workspace_working);
        executor.execute(() -> {
            try {
                String name = DriveWorkspaceManager.backup(this, new File(path));
                runOnUiThread(() -> status.setText(getString(R.string.drive_workspace_backup_done, name)));
            } catch (Exception error) { runOnUiThread(() -> showError(error)); }
        });
    }

    private void listBackups() {
        executor.execute(() -> {
            try {
                List<DocumentFile> backups = DriveWorkspaceManager.listBackups(this);
                runOnUiThread(() -> {
                    if (backups.isEmpty()) {
                        Toast.makeText(this, R.string.drive_workspace_no_backups, Toast.LENGTH_LONG).show();
                        return;
                    }
                    String[] labels = new String[backups.size()];
                    for (int i = 0; i < backups.size(); i++) labels[i] = backups.get(i).getName();
                    new AlertDialog.Builder(this).setTitle(R.string.drive_workspace_choose_backup)
                        .setItems(labels, (dialog, which) -> confirmRestore(backups.get(which)))
                        .setNegativeButton(android.R.string.cancel, null).show();
                });
            } catch (Exception error) { runOnUiThread(() -> showError(error)); }
        });
    }

    private void confirmRestore(DocumentFile snapshot) {
        String path = SdCardStorageManager.getWorkspacePath(this);
        if (path == null || !SdCardStorageManager.verifyConfiguredWorkspace(this)) {
            Toast.makeText(this, R.string.drive_workspace_no_local_workspace, Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.drive_workspace_restore)
            .setMessage(getString(R.string.drive_workspace_restore_warning, snapshot.getName()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.drive_workspace_restore, (dialog, which) -> {
                status.setText(R.string.drive_workspace_working);
                executor.execute(() -> {
                    try {
                        int count = DriveWorkspaceManager.restore(this, snapshot, new File(path));
                        runOnUiThread(() -> status.setText(getString(R.string.drive_workspace_restore_done, count)));
                    } catch (Exception error) { runOnUiThread(() -> showError(error)); }
                });
            }).show();
    }

    private void confirmDisconnect() {
        new AlertDialog.Builder(this).setTitle(R.string.drive_workspace_disconnect)
            .setMessage(R.string.drive_workspace_disconnect_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.drive_workspace_disconnect, (dialog, which) -> {
                DriveWorkspaceManager.disconnect(this);
                refreshStatus();
            }).show();
    }

    private void refreshStatus() {
        int requestId = statusGeneration.incrementAndGet();
        Context appContext = getApplicationContext();
        WeakReference<DriveWorkspaceActivity> activityReference = new WeakReference<>(this);
        STATUS_EXECUTOR.execute(() -> {
            String summary = buildStatusSummary(appContext);
            MAIN_HANDLER.post(() -> {
                DriveWorkspaceActivity activity = activityReference.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed() ||
                    activity.status == null || activity.statusGeneration.get() != requestId) return;
                activity.status.setText(summary);
            });
        });
    }

    private static String buildStatusSummary(Context context) {
        Uri uri = DriveWorkspaceManager.getTreeUri(context);
        String connection;
        if (uri == null) {
            connection = context.getString(R.string.drive_workspace_not_connected);
        } else {
            try {
                DocumentFile root = DriveWorkspaceManager.connectedRoot(context);
                String name = root.getName();
                connection = context.getString(R.string.drive_workspace_connected_to,
                    name == null ? uri.getAuthority() : name);
            } catch (Exception error) {
                connection = context.getString(R.string.drive_workspace_saved_unavailable);
            }
        }
        String automatic = WeeklyDriveBackupScheduler.isScheduled(context)
            ? context.getString(R.string.drive_workspace_weekly_scheduled)
            : (WeeklyDriveBackupScheduler.isEnabled(context)
                ? context.getString(R.string.drive_workspace_weekly_waiting)
                : context.getString(R.string.drive_workspace_weekly_disabled));
        return connection + "\n" + automatic + "\n" +
            WeeklyDriveBackupScheduler.getLastRunSummary(context);
    }

    private void showError(Exception error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        new AlertDialog.Builder(this).setTitle(R.string.drive_workspace_error)
            .setMessage(message).setPositiveButton(android.R.string.ok, null).show();
    }

    @Override protected void onDestroy() {
        statusGeneration.incrementAndGet();
        executor.shutdownNow();
        super.onDestroy();
    }

    private void addButton(LinearLayout parent, int label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        LinearLayout.LayoutParams lp = params();
        lp.topMargin = dp(10);
        parent.addView(button, lp);
        button.setOnClickListener(view -> action.run());
    }
    private LinearLayout.LayoutParams params() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
    }
    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
