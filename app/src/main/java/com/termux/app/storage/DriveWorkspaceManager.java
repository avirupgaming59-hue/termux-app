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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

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
        WeeklyDriveBackupScheduler.scheduleIfReady(context);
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
        WeeklyDriveBackupScheduler.scheduleIfReady(context);
    }

    /**
     * Create a complete timestamped Drive snapshot and verify every uploaded file by
     * reading it back and comparing its SHA-256 digest with the local source.
     */
    public static String backup(Context context, File workspace) throws IOException {
        File root = requireLocalRoot(workspace);
        DocumentFile drive = connectedRoot(context);
        DocumentFile backups = ensureBackupFolder(drive);

        String name = createSnapshotName(backups);
        DocumentFile snapshot = backups.createDirectory(name);
        if (snapshot == null) throw new IOException("Drive could not create a snapshot folder.");
        int[] copied = {0};
        try {
            copyLocalTreeVerified(context, root, root, snapshot, copied);
            return name;
        } catch (IOException error) {
            deleteDocumentTree(snapshot);
            throw error;
        }
    }

    private static DocumentFile ensureBackupFolder(DocumentFile drive) throws IOException {
        DocumentFile backups = drive.findFile(BACKUP_FOLDER);
        if (backups != null && !backups.isDirectory())
            throw new IOException("Backup folder name is already used by a file.");
        if (backups == null) backups = drive.createDirectory(BACKUP_FOLDER);
        if (backups == null) throw new IOException("Drive could not create the backup folder.");
        return backups;
    }

    private static String createSnapshotName(DocumentFile backups) throws IOException {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date());
        String candidate = "Workspace-" + stamp;
        for (int suffix = 1; backups.findFile(candidate) != null; suffix++)
            candidate = "Workspace-" + stamp + "-" + suffix;
        return candidate;
    }

    private static void copyLocalTreeVerified(Context context, File root, File directory,
                                              DocumentFile destination, int[] copied)
        throws IOException {
        ensureNotInterrupted();
        File safeDirectory = TermuxFileManagerStorage.requireSafe(root, directory);
        File[] children = safeDirectory.listFiles();
        if (children == null) throw new IOException("Could not read local folder: " + safeDirectory.getName());
        for (File child : children) {
            ensureNotInterrupted();
            File safe = TermuxFileManagerStorage.requireSafe(root, child);
            TermuxFileManagerStorage.validateName(safe.getName());
            if (safe.isDirectory()) {
                DocumentFile target = destination.createDirectory(safe.getName());
                if (target == null)
                    throw new IOException("Drive could not create folder: " + safe.getName());
                copyLocalTreeVerified(context, root, safe, target, copied);
            } else if (safe.isFile()) {
                String expected = sha256(safe);
                DocumentFile target = destination.createFile(mimeType(safe.getName()), safe.getName());
                if (target == null)
                    throw new IOException("Drive could not create file: " + safe.getName());
                try {
                    copyAndVerify(context, safe, target, expected);
                } catch (IOException error) {
                    target.delete();
                    throw error;
                }
                copied[0]++;
            } else {
                throw new IOException("Unsupported local item: " + safe.getName());
            }
        }
    }

    private static void copyAndVerify(Context context, File source, DocumentFile destination,
                                      String expectedSha256) throws IOException {
        ensureNotInterrupted();
        try (FileInputStream input = new FileInputStream(source);
             OutputStream output = context.getContentResolver()
                 .openOutputStream(destination.getUri(), "wt")) {
            if (output == null) throw new IOException("Drive could not open a destination file.");
            copy(input, output);
        }
        ensureNotInterrupted();
        String uploadedHash = sha256(context, destination);
        String sourceHashAfterCopy = sha256(source);
        if (!expectedSha256.equalsIgnoreCase(uploadedHash) ||
            !expectedSha256.equalsIgnoreCase(sourceHashAfterCopy))
            throw new IOException("Drive read-back verification failed for: " + source.getName());
    }

    private static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (FileInputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    ensureNotInterrupted();
                    digest.update(buffer, 0, count);
                }
            }
            return toHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable on this Android device.", error);
        }
    }

    private static String sha256(Context context, DocumentFile file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = context.getContentResolver().openInputStream(file.getUri())) {
                if (input == null) throw new IOException("Drive could not read: " + safeName(file));
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    ensureNotInterrupted();
                    digest.update(buffer, 0, count);
                }
            }
            return toHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable on this Android device.", error);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int unsigned = value & 0xff;
            if (unsigned < 16) result.append('0');
            result.append(Integer.toHexString(unsigned));
        }
        return result.toString();
    }

    private static void ensureNotInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted())
            throw new IOException("The automatic weekly Drive backup was interrupted.");
    }

    private static void deleteDocumentTree(DocumentFile file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            DocumentFile[] children = file.listFiles();
            if (children != null) {
                for (DocumentFile child : children) deleteDocumentTree(child);
            }
        }
        file.delete();
    }

    public static List<DocumentFile> listBackups(Context context) throws IOException {
        DocumentFile backups = connectedRoot(context).findFile(BACKUP_FOLDER);
        List<DocumentFile> result = new ArrayList<>();
        if (backups == null) return result;
        if (!backups.isDirectory()) throw new IOException("Drive backup location is invalid.");
        DocumentFile[] children = backups.listFiles();
        if (children == null) throw new IOException("Drive could not list the backup folders.");
        for (DocumentFile child : children) if (child.isDirectory()) result.add(child);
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

    private static void restoreTree(Context context, DocumentFile source, File root,
                                    File destination, int[] restored) throws IOException {
        ensureNotInterrupted();
        DocumentFile[] children = source.listFiles();
        if (children == null) throw new IOException("Drive could not list the selected snapshot.");
        for (DocumentFile child : children) {
            ensureNotInterrupted();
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
        while ((count = input.read(buffer)) != -1) {
            ensureNotInterrupted();
            output.write(buffer, 0, count);
        }
        ensureNotInterrupted();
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
