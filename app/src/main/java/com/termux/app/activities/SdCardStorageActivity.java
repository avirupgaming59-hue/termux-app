package com.termux.app.activities;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.storage.SdCardStorageManager;

import java.io.File;

/** UI for selecting and verifying an external SD-card workspace. */
public class SdCardStorageActivity extends AppCompatActivity {

    private static final int REQUEST_SD_TREE = 4817;
    private static final int REQUEST_STORAGE_PERMISSION = 4818;
    private TextView statusView;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.sd_storage_title);

        ScrollView scrollView = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding);
        scrollView.addView(content);

        TextView heading = new TextView(this);
        heading.setText(R.string.sd_storage_heading);
        heading.setTextSize(20);
        content.addView(heading, matchWrap());

        TextView explanation = new TextView(this);
        explanation.setText(R.string.sd_storage_explanation);
        explanation.setTextSize(14);
        addSpaced(content, explanation);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        addSpaced(content, statusView);

        Button selectButton = new Button(this);
        selectButton.setText(R.string.sd_storage_select);
        selectButton.setOnClickListener(view -> selectSdCardFolder());
        addSpaced(content, selectButton);

        Button verifyButton = new Button(this);
        verifyButton.setText(R.string.sd_storage_verify);
        verifyButton.setOnClickListener(view -> verifyWorkspace());
        addSpaced(content, verifyButton);

        Button disableButton = new Button(this);
        disableButton.setText(R.string.sd_storage_disable);
        disableButton.setOnClickListener(view -> confirmDisable());
        addSpaced(content, disableButton);

        setContentView(scrollView);
        refreshStatus();
    }

    private void selectSdCardFolder() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ||
             checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)) {
            requestPermissions(new String[] {
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQUEST_STORAGE_PERMISSION);
            return;
        }
        openFolderPicker();
    }

    private void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_SD_TREE);
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.sd_storage_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_STORAGE_PERMISSION) return;
        boolean granted = grantResults.length >= 2 &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED &&
            grantResults[1] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            openFolderPicker();
        } else {
            Toast.makeText(this, R.string.sd_storage_permission_required, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SD_TREE || resultCode != RESULT_OK || data == null)
            return;

        Uri treeUri = data.getData();
        int flags = data.getFlags();
        new AlertDialog.Builder(this)
            .setTitle(R.string.sd_storage_confirm_title)
            .setMessage(R.string.sd_storage_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sd_storage_activate, (dialog, which) -> activate(treeUri, flags))
            .show();
    }

    private void activate(Uri treeUri, int flags) {
        try {
            File workspace = SdCardStorageManager.activate(this, treeUri, flags);
            Toast.makeText(this, getString(R.string.sd_storage_activated), Toast.LENGTH_LONG).show();
            statusView.setText(getString(R.string.sd_storage_status_active, workspace.getAbsolutePath()));
        } catch (Exception e) {
            String message = e.getMessage();
            if (message == null || message.trim().isEmpty())
                message = e.getClass().getSimpleName();
            statusView.setText(getString(R.string.sd_storage_status_error, message));
        }
    }

    private void verifyWorkspace() {
        boolean valid = SdCardStorageManager.verifyConfiguredWorkspace(this);
        Toast.makeText(this, valid ? R.string.sd_storage_verify_ok : R.string.sd_storage_verify_failed,
            Toast.LENGTH_LONG).show();
        refreshStatus();
    }

    private void confirmDisable() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.sd_storage_disable_title)
            .setMessage(R.string.sd_storage_disable_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sd_storage_disable, (dialog, which) -> disableWorkspace())
            .show();
    }

    private void disableWorkspace() {
        try {
            SdCardStorageManager.deactivate(this);
            Toast.makeText(this, R.string.sd_storage_disabled, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.sd_storage_status_error, e.getMessage()),
                Toast.LENGTH_LONG).show();
        }
        refreshStatus();
    }

    private void refreshStatus() {
        String path = SdCardStorageManager.getWorkspacePath(this);
        if (path == null) {
            statusView.setText(R.string.sd_storage_status_not_configured);
        } else if (SdCardStorageManager.verifyConfiguredWorkspace(this)) {
            statusView.setText(getString(R.string.sd_storage_status_active, path));
        } else {
            statusView.setText(getString(R.string.sd_storage_status_unavailable, path));
        }
    }

    private void addSpaced(LinearLayout parent, android.view.View view) {
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(12);
        parent.addView(view, params);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
