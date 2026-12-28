package com.termux.app.activities;

import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.termux.R;
import com.termux.app.storage.SdCardStorageManager;
import com.termux.app.storage.TermuxFileManagerStorage;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * File manager for Termux's own private app-data directory and its opt-in SD workspace.
 * It never requests root and never traverses outside either selected root.
 */
public class TermuxFileManagerActivity extends AppCompatActivity {
    private static final int REQUEST_IMPORT_FILE = 6201;
    private static final int REQUEST_EXPORT_FILE = 6202;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private File internalRoot;
    private File currentRoot;
    private File currentDirectory;
    private boolean showingSdCard;
    private boolean initializingSpinner = true;
    private File pendingExportSource;
    private File pendingExportRoot;

    private Spinner rootSpinner;
    private TextView pathView;
    private TextView noticeView;
    private ListView fileListView;
    private ArrayAdapter<File> fileAdapter;
    private Button refreshButton;
    private Button newButton;
    private Button importButton;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.file_manager_title);

        try {
            internalRoot = new File(getApplicationInfo().dataDir).getCanonicalFile();
            currentRoot = internalRoot;
            currentDirectory = internalRoot;
        } catch (IOException e) {
            Toast.makeText(this, R.string.file_manager_root_error, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        buildContentView();
        refreshDirectory();
    }

    private void buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(12);
        root.setPadding(padding, padding, padding, padding);

        noticeView = new TextView(this);
        noticeView.setText(R.string.file_manager_notice);
        noticeView.setTextSize(12);
        root.addView(noticeView, matchWrap());

        LinearLayout rootRow = new LinearLayout(this);
        rootRow.setOrientation(LinearLayout.HORIZONTAL);
        rootSpinner = new Spinner(this);
        ArrayAdapter<String> rootNames = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item,
            new String[] {
                getString(R.string.file_manager_internal),
                getString(R.string.file_manager_sd_card)
            });
        rootNames.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        rootSpinner.setAdapter(rootNames);
        rootRow.addView(rootSpinner, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        refreshButton = new Button(this);
        refreshButton.setText(R.string.file_manager_refresh);
        refreshButton.setOnClickListener(view -> refreshDirectory());
        rootRow.addView(refreshButton, wrapWrap());
        root.addView(rootRow, matchWrap());

        rootSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (initializingSpinner) {
                    initializingSpinner = false;
                    return;
                }
                switchStorageRoot(position == 1);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);

        newButton = new Button(this);
        newButton.setText(R.string.file_manager_new);
        newButton.setOnClickListener(view -> showCreateMenu());
        actionRow.addView(newButton, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        importButton = new Button(this);
        importButton.setText(R.string.file_manager_import);
        importButton.setOnClickListener(view -> importFile());
        actionRow.addView(importButton, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(actionRow, matchWrap());

        LinearLayout workspaceRow = new LinearLayout(this);
        workspaceRow.setOrientation(LinearLayout.HORIZONTAL);

        Button workspaceButton = new Button(this);
        workspaceButton.setText(R.string.file_manager_configure_workspace);
        workspaceButton.setOnClickListener(view ->
            startActivity(new Intent(this, SdCardStorageActivity.class)));
        workspaceRow.addView(workspaceButton, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button driveButton = new Button(this);
        driveButton.setText(R.string.file_manager_drive);
        driveButton.setOnClickListener(view ->
            startActivity(new Intent(this, DriveWorkspaceActivity.class)));
        workspaceRow.addView(driveButton, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(workspaceRow, matchWrap());

        pathView = new TextView(this);
        pathView.setTextSize(12);
        pathView.setPadding(0, dp(8), 0, dp(8));
        root.addView(pathView, matchWrap());

        fileListView = new ListView(this);
        fileAdapter = new ArrayAdapter<File>(this, android.R.layout.simple_list_item_1,
            new ArrayList<File>()) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView rowView = (TextView) super.getView(position, convertView, parent);
                File item = getItem(position);
                rowView.setText((item.isDirectory() ? "[DIR]  " : "[FILE]  ") + item.getName());
                rowView.setPadding(dp(10), dp(10), dp(10), dp(10));
                return rowView;
            }
        };
        fileListView.setAdapter(fileAdapter);
        fileListView.setOnItemClickListener((parent, view, position, id) -> {
            File selected = fileAdapter.getItem(position);
            if (selected == null) return;
            if (selected.isDirectory()) {
                currentDirectory = selected;
                refreshDirectory();
            } else {
                showItemActions(selected);
            }
        });
        fileListView.setOnItemLongClickListener((parent, view, position, id) -> {
            File selected = fileAdapter.getItem(position);
            if (selected != null) showItemActions(selected);
            return true;
        });
        root.addView(fileListView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void switchStorageRoot(boolean useSdCard) {
        if (useSdCard) {
            String path = SdCardStorageManager.getWorkspacePath(this);
            if (path == null || !SdCardStorageManager.verifyConfiguredWorkspace(this)) {
                Toast.makeText(this, R.string.file_manager_sd_not_ready, Toast.LENGTH_LONG).show();
                rootSpinner.setSelection(0);
                return;
            }
            try {
                currentRoot = new File(path).getCanonicalFile();
                showingSdCard = true;
            } catch (IOException e) {
                Toast.makeText(this, R.string.file_manager_sd_not_ready, Toast.LENGTH_LONG).show();
                rootSpinner.setSelection(0);
                return;
            }
        } else {
            currentRoot = internalRoot;
            showingSdCard = false;
        }
        currentDirectory = currentRoot;
        refreshDirectory();
    }

    private void refreshDirectory() {
        if (currentRoot == null || currentDirectory == null) return;
        try {
            currentDirectory = TermuxFileManagerStorage.requireSafe(currentRoot, currentDirectory);
            List<File> children = TermuxFileManagerStorage.listChildren(currentRoot, currentDirectory);
            fileAdapter.clear();
            fileAdapter.addAll(children);
            fileAdapter.notifyDataSetChanged();

            String rootPath = currentRoot.getCanonicalPath();
            String directoryPath = currentDirectory.getCanonicalPath();
            String relative = directoryPath.equals(rootPath) ? "/" :
                directoryPath.substring(rootPath.length() + 1);
            pathView.setText(getString(R.string.file_manager_path, showingSdCard ?
                getString(R.string.file_manager_sd_card) : getString(R.string.file_manager_internal), relative));
        } catch (IOException e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
            currentDirectory = currentRoot;
            if (currentDirectory != null) {
                try {
                    fileAdapter.clear();
                    fileAdapter.addAll(TermuxFileManagerStorage.listChildren(currentRoot, currentRoot));
                    fileAdapter.notifyDataSetChanged();
                } catch (IOException ignored) {
                    // Keep the current screen empty if the root becomes unavailable.
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (rootSpinner == null || initializingSpinner) return;
        boolean configured = SdCardStorageManager.verifyConfiguredWorkspace(this);
        if (configured != showingSdCard) {
            rootSpinner.setSelection(configured ? 1 : 0);
            switchStorageRoot(configured);
        }
    }

    @Override
    public void onBackPressed() {
        if (currentRoot != null && currentDirectory != null &&
            !currentDirectory.equals(currentRoot)) {
            File parent = currentDirectory.getParentFile();
            if (parent != null) {
                currentDirectory = parent;
                refreshDirectory();
                return;
            }
        }
        super.onBackPressed();
    }

    private void showCreateMenu() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.file_manager_new)
            .setItems(new String[] {
                getString(R.string.file_manager_new_file),
                getString(R.string.file_manager_new_folder)
            }, (dialog, which) -> showCreateDialog(which == 0))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void showCreateDialog(boolean createFile) {
        EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setHint(createFile ? R.string.file_manager_file_name : R.string.file_manager_folder_name);
        new AlertDialog.Builder(this)
            .setTitle(createFile ? R.string.file_manager_new_file : R.string.file_manager_new_folder)
            .setView(nameInput)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.file_manager_create, (dialog, which) -> {
                String name = nameInput.getText().toString();
                try {
                    if (createFile) TermuxFileManagerStorage.createFile(currentRoot, currentDirectory, name);
                    else TermuxFileManagerStorage.createDirectory(currentRoot, currentDirectory, name);
                    refreshDirectory();
                } catch (IOException e) {
                    showError(e);
                }
            })
            .show();
    }

    private void importFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_IMPORT_FILE);
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.file_manager_import_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_EXPORT_FILE) {
            File source = pendingExportSource;
            File root = pendingExportRoot;
            pendingExportSource = null;
            pendingExportRoot = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null ||
                source == null || root == null) return;

            Uri destination = data.getData();
            runIoOperation(() -> {
                try (OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new IOException("Android could not open the export destination.");
                    if (source.isDirectory()) {
                        TermuxFileManagerStorage.writeDirectoryZip(root, source, output);
                    } else {
                        copyFileToOutput(source, output);
                    }
                }
            }, R.string.file_manager_exporting);
            return;
        }

        if (requestCode != REQUEST_IMPORT_FILE || resultCode != RESULT_OK ||
            data == null || data.getData() == null) return;

        Uri uri = data.getData();
        String displayName = getDisplayName(uri);
        if (displayName == null || displayName.trim().isEmpty()) {
            displayName = uri.getLastPathSegment();
            if (displayName == null || displayName.trim().isEmpty()) displayName = "imported-file";
        }
        final String finalName = displayName;
        final File destinationDirectory = currentDirectory;
        final File destinationRoot = currentRoot;

        runIoOperation(() -> {
            TermuxFileManagerStorage.validateName(finalName);
            File target = TermuxFileManagerStorage.uniqueChild(destinationRoot, destinationDirectory, finalName);
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Android could not open the selected file.");
                try (FileOutputStream output = new FileOutputStream(target, false)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    output.getFD().sync();
                }
            }
        }, R.string.file_manager_importing);
    }

    private String getDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri,
                new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (RuntimeException ignored) {
            // Use the URI path segment as a fallback.
        } finally {
            if (cursor != null) cursor.close();
        }
        return null;
    }

    private void showItemActions(File item) {
        try {
            TermuxFileManagerStorage.requireSafe(currentRoot, item);
        } catch (IOException e) {
            showError(e);
            return;
        }
        String[] actions = item.isDirectory()
            ? new String[] {
                getString(R.string.file_manager_open),
                getString(R.string.file_manager_share),
                getString(R.string.file_manager_export_zip),
                getString(R.string.file_manager_copy),
                getString(R.string.file_manager_move),
                getString(R.string.file_manager_rename),
                getString(R.string.file_manager_delete)
            }
            : new String[] {
                getString(R.string.file_manager_edit),
                getString(R.string.file_manager_share),
                getString(R.string.file_manager_export),
                getString(R.string.file_manager_copy),
                getString(R.string.file_manager_move),
                getString(R.string.file_manager_rename),
                getString(R.string.file_manager_delete)
            };

        new AlertDialog.Builder(this)
            .setTitle(item.getName())
            .setItems(actions, (dialog, which) -> {
                if (which == 0) {
                    if (item.isDirectory()) {
                        currentDirectory = item;
                        refreshDirectory();
                    } else {
                        editTextFile(item);
                    }
                } else if (which == 1) {
                    shareItem(item);
                } else if (which == 2) {
                    exportItem(item);
                } else if (which == 3) {
                    chooseTransferDestination(item, false);
                } else if (which == 4) {
                    confirmMove(item);
                } else if (which == 5) {
                    renameItem(item);
                } else if (which == 6) {
                    confirmDelete(item);
                }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void exportItem(File item) {
        try {
            TermuxFileManagerStorage.requireSafe(currentRoot, item);
            pendingExportSource = item;
            pendingExportRoot = currentRoot;
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(item.isDirectory() ? "application/zip" : getMimeType(item));
            intent.putExtra(Intent.EXTRA_TITLE, item.isDirectory() ? item.getName() + ".zip" : item.getName());
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(intent, REQUEST_EXPORT_FILE);
        } catch (Exception error) {
            pendingExportSource = null;
            pendingExportRoot = null;
            showError(error);
        }
    }

    private void shareItem(File item) {
        final File sourceRoot = currentRoot;
        try {
            TermuxFileManagerStorage.requireSafe(sourceRoot, item);
        } catch (IOException error) {
            showError(error);
            return;
        }

        setControlsEnabled(false);
        ioExecutor.execute(() -> {
            File sharedFile = item;
            try {
                boolean isDirectory = item.isDirectory();
                String filesRoot = getFilesDir().getCanonicalPath();
                String itemPath = item.getCanonicalPath();
                boolean alreadyShareable = !isDirectory &&
                    itemPath.startsWith(filesRoot + File.separator);
                if (!alreadyShareable) {
                    File shareDirectory = new File(getCacheDir(), "file-manager-shared");
                    if (!shareDirectory.isDirectory() && !shareDirectory.mkdirs())
                        throw new IOException("Could not create the temporary share folder.");
                    String extension = isDirectory ? ".zip" : getExtension(item.getName());
                    if (extension.isEmpty()) extension = ".bin";
                    sharedFile = File.createTempFile("share-", extension, shareDirectory);
                    try (FileOutputStream output = new FileOutputStream(sharedFile, false)) {
                        if (isDirectory) {
                            TermuxFileManagerStorage.writeDirectoryZip(sourceRoot, item, output);
                        } else {
                            copyFileToOutput(item, output);
                        }
                    }
                }

                Uri contentUri = FileProvider.getUriForFile(this,
                    getPackageName() + ".filemanager.provider", sharedFile);
                final Uri finalUri = contentUri;
                final String mime = isDirectory ? "application/zip" : getMimeType(item);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setControlsEnabled(true);
                    try {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType(mime);
                        send.putExtra(Intent.EXTRA_STREAM, finalUri);
                        send.setClipData(ClipData.newUri(getContentResolver(), item.getName(), finalUri));
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(send, getString(R.string.file_manager_share_chooser)));
                    } catch (RuntimeException error) {
                        showError(error);
                    }
                });
            } catch (Exception error) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setControlsEnabled(true);
                    showError(error);
                });
            }
        });
    }

    private static void copyFileToOutput(File source, OutputStream output) throws IOException {
        try (FileInputStream input = new FileInputStream(source)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
        }
    }

    private static String getExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 && dot < fileName.length() - 1 ? "." + fileName.substring(dot + 1) : "";
    }

    private static String getMimeType(File file) {
        String extension = getExtension(file.getName());
        if (!extension.isEmpty()) {
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                extension.substring(1).toLowerCase(java.util.Locale.US));
            if (mime != null) return mime;
        }
        return "application/octet-stream";
    }

    private void editTextFile(File file) {
        try {
            String text = TermuxFileManagerStorage.readUtf8Text(currentRoot, file);
            EditText editor = new EditText(this);
            editor.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
            editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            editor.setText(text);
            editor.setSelection(editor.length());

            ScrollView scroll = new ScrollView(this);
            int padding = dp(12);
            scroll.setPadding(padding, padding, padding, padding);
            scroll.addView(editor, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.file_manager_edit_title, file.getName()))
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.file_manager_save, null)
                .create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String updatedText = editor.getText().toString();
                    try {
                        TermuxFileManagerStorage.writeUtf8TextAtomically(currentRoot, file, updatedText);
                        Toast.makeText(this, R.string.file_manager_saved, Toast.LENGTH_SHORT).show();
                        dialog.dismiss();
                    } catch (IOException e) {
                        showError(e);
                    }
                }));
            dialog.show();
        } catch (IOException e) {
            showError(e);
        }
    }

    private void renameItem(File item) {
        EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setText(item.getName());
        nameInput.setSelection(nameInput.length());
        new AlertDialog.Builder(this)
            .setTitle(R.string.file_manager_rename)
            .setView(nameInput)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.file_manager_save, (dialog, which) -> {
                try {
                    TermuxFileManagerStorage.rename(currentRoot, item, nameInput.getText().toString());
                    refreshDirectory();
                } catch (IOException e) {
                    showError(e);
                }
            })
            .show();
    }

    private void confirmDelete(File item) {
        new AlertDialog.Builder(this)
            .setTitle(R.string.file_manager_delete)
            .setMessage(getString(R.string.file_manager_confirm_delete, item.getAbsolutePath()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.file_manager_delete, (dialog, which) ->
                runIoOperation(() -> TermuxFileManagerStorage.delete(currentRoot, item),
                    R.string.file_manager_deleting))
            .show();
    }

    private void confirmMove(File item) {
        new AlertDialog.Builder(this)
            .setTitle(R.string.file_manager_move)
            .setMessage(getString(R.string.file_manager_confirm_move, item.getName()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.file_manager_move, (dialog, which) ->
                chooseTransferDestination(item, true))
            .show();
    }

    private void chooseTransferDestination(File item, boolean move) {
        File destinationRoot;
        try {
            if (showingSdCard) {
                destinationRoot = internalRoot;
            } else {
                String path = SdCardStorageManager.getWorkspacePath(this);
                if (path == null || !SdCardStorageManager.verifyConfiguredWorkspace(this)) {
                    Toast.makeText(this, R.string.file_manager_sd_not_ready, Toast.LENGTH_LONG).show();
                    return;
                }
                destinationRoot = new File(path).getCanonicalFile();
            }
            showDestinationPicker(item, move, destinationRoot, destinationRoot);
        } catch (IOException e) {
            showError(e);
        }
    }

    private void showDestinationPicker(File source, boolean move, File destinationRoot, File directory) {
        try {
            File safeDirectory = TermuxFileManagerStorage.requireSafe(destinationRoot, directory);
            List<File> children = TermuxFileManagerStorage.listChildren(destinationRoot, safeDirectory);
            List<File> folders = new ArrayList<>();
            for (File child : children) if (child.isDirectory()) folders.add(child);

            List<String> labels = new ArrayList<>();
            boolean hasParent = !safeDirectory.equals(destinationRoot);
            if (hasParent) labels.add("..");
            for (File folder : folders) labels.add("[DIR] " + folder.getName());

            AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.file_manager_choose_destination, safeDirectory.getAbsolutePath()))
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (hasParent && which == 0) {
                        File parent = safeDirectory.getParentFile();
                        if (parent != null) showDestinationPicker(source, move, destinationRoot, parent);
                        return;
                    }
                    int folderIndex = which - (hasParent ? 1 : 0);
                    if (folderIndex >= 0 && folderIndex < folders.size()) {
                        showDestinationPicker(source, move, destinationRoot, folders.get(folderIndex));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.file_manager_choose_this_folder, (d, which) ->
                    runIoOperation(() -> TermuxFileManagerStorage.copy(
                        currentRoot, source, destinationRoot, safeDirectory, move),
                        move ? R.string.file_manager_moving : R.string.file_manager_copying))
                .create();
            dialog.show();
        } catch (IOException e) {
            showError(e);
        }
    }

    private void runIoOperation(IoOperation operation, int progressMessage) {
        final File directoryAfterOperation = currentDirectory;
        setControlsEnabled(false);
        Toast.makeText(this, progressMessage, Toast.LENGTH_SHORT).show();
        ioExecutor.execute(() -> {
            Exception failure = null;
            try {
                operation.run();
            } catch (Exception e) {
                failure = e;
            }
            final Exception result = failure;
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                setControlsEnabled(true);
                if (result != null) showError(result);
                currentDirectory = directoryAfterOperation;
                refreshDirectory();
                if (result == null) Toast.makeText(this, R.string.file_manager_operation_done, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void setControlsEnabled(boolean enabled) {
        rootSpinner.setEnabled(enabled);
        refreshButton.setEnabled(enabled);
        newButton.setEnabled(enabled);
        importButton.setEnabled(enabled);
        fileListView.setEnabled(enabled);
    }

    private void showError(Exception error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    private interface IoOperation {
        void run() throws Exception;
    }
}
