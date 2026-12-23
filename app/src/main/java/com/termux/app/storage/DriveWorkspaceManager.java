package com.termux.app.storage;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.webkit.MimeTypeMap;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** SAF-based Drive snapshots. Cloud documents are not mounted as a POSIX filesystem. */
public final class DriveWorkspaceManager {
    private static final String PREFS = "termux_drive_workspace";
    private static final String TREE = "tree_uri";
    private static final String BACKUP_FOLDER = "Termux Workspace Backups";
    private static final int BUFFER_SIZE = 64 * 1024;

    private DriveWorkspaceManager() {}

    public static Uri getTreeUri(Context context) {
        String value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TREE, null);
        return value == null ? null : Uri.parse(value);
    }

    public static void connect(Context context, Uri uri, int grantedFlags) throws IOException {
        if (uri == null) throw new IOException("No folder was selected.");
        int flags = grantedFlags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0 ||
            (flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0)
            throw new IOException("Android did not grant read and write access.");
        try {
            context.getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (SecurityException | UnsupportedOperationException error) {
            throw new IOException("Could not retain access to the selected cloud folder.", error);
        }

        DocumentFile root = DocumentFile.fromTreeUri(context, uri);
        if (root == null || !root.isDirectory() || !root.canRead() || !root.canWrite()) {
            try { context.getContentResolver().releasePersistableUriPermission(uri, flags); }
            catch (SecurityException ignored) {}
            throw new IOException("The selected folder is not readable and writable.");
        }

        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String previous = preferences.getString(TREE, null);
        preferences.edit().putString(TREE, uri.toString()).apply();
        if (previous != null && !previous.equals(uri.toString())) {
            try {
                context.getContentResolver().releasePersistableUriPermission(Uri.parse(previous),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) {}
        }
    }

    public static DocumentFile connectedRoot(Context context) throws IOException {
        Uri uri = getTreeUri(context);
        if (uri == null) throw new IOException("Connect a Google Drive folder first.");
        DocumentFile root = DocumentFile.fromTreeUri(context, uri);
        if (root == null || !root.exists() || !root.isDirectory() || !root.canRead() || !root.canWrite())
            throw new IOException("The connected cloud folder is unavailable. Reconnect it.");
        return root;
    }

    public static void disconnect(Context context) {
        Uri uri = getTreeUri(context);
        if (uri != null) {
            try {
                context.getContentResolver().releasePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) {}
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
    }

    public static String backup(Context context, File workspace) throws IOException {
        File root = requireLocalRoot(workspace);
        DocumentFile drive = connectedRoot(context);
        DocumentFile backups = drive.findFile(BACKUP_FOLDER);
        if (backups != null && !backups.isDirectory()) throw new IOException("Backup folder name is already used by a file.");
        if (backups == null) backups = drive.createDirectory(BACKUP_FOLDER);
        if (backups == null) throw new IOException("Drive could not create the backup folder.");

        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "Workspace-" + stamp;
        for (int suffix = 1; backups.findFile(name) != null; suffix++)
            name = "Workspace-" + stamp + "-" + suffix;
        DocumentFile snapshot = backups.createDirectory(name);
        if (snapshot == null) throw new IOException("Drive could not create a snapshot folder.");
        try {
            copyLocalTree(context, root, root, snapshot);
            return name;
        } catch (IOException error) {
            snapshot.delete();
            throw error;
        }
    }

    public static List<DocumentFile> listBackups(Context context) throws IOException {
        DocumentFile backups = connectedRoot(context).findFile(BACKUP_FOLDER);
        List<DocumentFile> result = new ArrayList<>();
        if (backups == null) return result;
        if (!backups.isDirectory()) throw new IOException("Drive backup location is invalid.");
        for (DocumentFile child : backups.listFiles()) if (child.isDirectory()) result.add(child);
        result.sort((a, b) -> safeName(b).compareToIgnoreCase(safeName(a)));
        return result;
    }

    public static int restore(Context context, DocumentFile snapshot, File workspace) throws IOException {
        File root = requireLocalRoot(workspace);
        if (snapshot == null || !snapshot.isDirectory()) throw new IOException("Selected snapshot is not a folder.");
        int[] restored = {0};
        restoreTree(context, snapshot, root, root, restored);
        return restored[0];
    }

    private static File requireLocalRoot(File workspace) throws IOException {
        if (workspace == null || !workspace.isDirectory()) throw new IOException("Choose a local workspace first.");
        File root = workspace.getCanonicalFile();
        if (!root.equals(workspace.getAbsoluteFile())) throw new IOException("Workspace root cannot be a symbolic link.");
        return root;
    }

    private static void copyLocalTree(Context context, File root, File directory,
                                      DocumentFile destination) throws IOException {
        File safeDirectory = TermuxFileManagerStorage.requireSafe(root, directory);
        File[] children = safeDirectory.listFiles();
        if (children == null) throw new IOException("Could not read the local workspace.");
        for (File child : children) {
            File safe = TermuxFileManagerStorage.requireSafe(root, child);
            TermuxFileManagerStorage.validateName(safe.getName());
            if (safe.isDirectory()) {
                DocumentFile target = destination.createDirectory(safe.getName());
                if (target == null) throw new IOException("Drive could not create folder: " + safe.getName());
                copyLocalTree(context, root, safe, target);
            } else if (safe.isFile()) {
                DocumentFile target = destination.createFile(mimeType(safe.getName()), safe.getName());
                if (target == null) throw new IOException("Drive could not create file: " + safe.getName());
                try (FileInputStream input = new FileInputStream(safe);
                     OutputStream output = context.getContentResolver().openOutputStream(target.getUri(), "wt")) {
                    if (output == null) throw new IOException("Drive could not open file: " + safe.getName());
                    copy(input, output);
                } catch (IOException error) {
                    target.delete();
                    throw error;
                }
            } else throw new IOException("Unsupported local item: " + safe.getName());
        }
    }

    private static void restoreTree(Context context, DocumentFile source, File root,
                                    File destination, int[] restored) throws IOException {
        for (DocumentFile child : source.listFiles()) {
            String name = child.getName();
            TermuxFileManagerStorage.validateName(name);
            File target = TermuxFileManagerStorage.uniqueChild(root, destination, name);
            if (child.isDirectory()) {
                if (!target.mkdir()) throw new IOException("Could not create restored folder: " + name);
                restoreTree(context, child, root, target, restored);
            } else if (child.isFile()) {
                try (InputStream input = context.getContentResolver().openInputStream(child.getUri());
                     FileOutputStream output = new FileOutputStream(target, false)) {
                    if (input == null) throw new IOException("Drive could not read file: " + name);
                    copy(input, output);
                    output.getFD().sync();
                    restored[0]++;
                } catch (IOException error) {
                    target.delete();
                    throw error;
                }
            } else throw new IOException("Unsupported item in Drive snapshot: " + name);
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        output.flush();
    }

    private static String mimeType(String name) {
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                name.substring(dot + 1).toLowerCase(Locale.US));
            if (type != null) return type;
        }
        return "application/octet-stream";
    }

    private static String safeName(DocumentFile file) {
        String name = file.getName();
        return name == null ? "" : name;
    }
}
