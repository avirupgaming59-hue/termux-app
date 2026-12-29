package com.termux.app.activities;

import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.storage.StorageCleanerManager;
import com.termux.app.storage.StorageCleanerScheduler;

import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Settings UI for the opt-in daily cache audit and cleanup. */
public final class StorageCleanerActivity extends AppCompatActivity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TextView status;
    private Switch enabledSwitch;
    private Button runButton;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setTitle(R.string.storage_cleaner_title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content);

        TextView explanation = new TextView(this);
        explanation.setText(R.string.storage_cleaner_notice);
        explanation.setTextSize(14);
        content.addView(explanation, params());

        enabledSwitch = new Switch(this);
        enabledSwitch.setText(R.string.storage_cleaner_enable);
        enabledSwitch.setChecked(StorageCleanerScheduler.isEnabled(this));
        enabledSwitch.setOnCheckedChangeListener((button, enabled) -> {
            StorageCleanerScheduler.setEnabled(this, enabled);
            runButton.setEnabled(enabled);
            refreshStatus();
            Toast.makeText(this, enabled ? R.string.storage_cleaner_enabled :
                R.string.storage_cleaner_disabled, Toast.LENGTH_LONG).show();
        });
        LinearLayout.LayoutParams switchParams = params();
        switchParams.topMargin = dp(18);
        content.addView(enabledSwitch, switchParams);

        status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(0, dp(16), 0, dp(16));
        content.addView(status, params());

        runButton = new Button(this);
        runButton.setText(R.string.storage_cleaner_run_now);
        runButton.setOnClickListener(view -> runNow());
        runButton.setEnabled(StorageCleanerScheduler.isEnabled(this));
        content.addView(runButton, params());

        setContentView(scroll);
        refreshStatus();
    }

    private void runNow() {
        if (!StorageCleanerScheduler.isEnabled(this)) return;
        runButton.setEnabled(false);
        status.setText(R.string.storage_cleaner_running);
        executor.execute(() -> {
            String summary;
            try {
                StorageCleanerManager.Result result =
                    StorageCleanerManager.cleanKnownCaches(this);
                summary = result.toSummary();
                StorageCleanerScheduler.recordRun(this, summary);
            } catch (Exception error) {
                summary = getString(R.string.storage_cleaner_error, error.getMessage());
                StorageCleanerScheduler.recordRun(this, summary);
            }
            final String finalSummary = summary;
            runOnUiThread(() -> {
                status.setText(finalSummary);
                runButton.setEnabled(StorageCleanerScheduler.isEnabled(StorageCleanerActivity.this));
            });
        });
    }

    private void refreshStatus() {
        long last = StorageCleanerScheduler.getLastRun(this);
        String time = last == 0L ? getString(R.string.storage_cleaner_never) :
            DateFormat.getDateTimeInstance().format(new Date(last));
        status.setText(getString(R.string.storage_cleaner_status,
            StorageCleanerScheduler.isEnabled(this) ?
                getString(R.string.storage_cleaner_status_on) :
                getString(R.string.storage_cleaner_status_off),
            time, StorageCleanerScheduler.getLastSummary(this)));
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private LinearLayout.LayoutParams params() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
