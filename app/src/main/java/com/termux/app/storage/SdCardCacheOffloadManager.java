package com.termux.app.storage;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;

/**
 * Moves only regenerable package/tool caches to the selected SD workspace.
 * Executables, Termux PREFIX, configuration, credentials and project files are never moved.
 */
public final class SdCardCacheOffloadManager {
    private static final long MINIMUM_AGE_MILLIS = 24L * 60L * 60L * 1000L;
    private static final int BUFFER_SIZE = 64 * 1024;

    private SdCardCacheOffloadManager() {}

    public static Result offloadOldCaches(Context context) throws IOException {
        String workspacePath = SdCardStorageManager.getWorkspacePath(context);
        if (workspacePath == null || !SdCardStorageManager.verifyConfiguredWorkspace(context))
            throw new IOException("The configured SD-card workspace is unavailable.");

        File workspace = new File(workspacePath).getCanonicalFile();
        File cacheRoot = new File(workspace, "Termux-Cache");
        ensureDirectory(workspace, new File(cacheRoot, "xdg"));
        ensureDirectory(workspace, new File(cacheRoot, "npm"));
        ensureDirectory(workspace, new File(cacheRoot, "bun"));

        File home = TermuxConstants.TERMUX_HOME_DIR;
        long cutoff = System.currentTimeMillis() - MINIMUM_AGE_MILLIS;
        Result result = new Result();

        transferTree(workspace, new File(home, ".cache"), new File(cacheRoot, "xdg"), cutoff, result);
        transferTree(workspace, new File(home, ".npm"), new File(cacheRoot, "npm"), cutoff, result);
        transferTree(workspace, new File(home, ".bun/install/cache"), new File(cacheRoot, "bun"), cutoff, result);

        return result;
    }

    private static void transferTree(File workspace, File source, File destination,
                                     long cutoff, Result result) throws IOException {
        if (!source.exists() || isSymbolicLink(source)) return;

        if (source.isDirectory()) {
            File[] children = source.listFiles();
            if (children == null) return;
            for (File child : children) {
                transferTree(workspace, child, new File(destination, child.getName()), cutoff, result);
            }
            return;
        }

        if (!source.isFile() || source.lastModified() <= 0L ||
            source.lastModified() > cutoff || isSymbolicLink(source)) return;

        if (copyVerifyAndDelete(workspace, source, destination)) {
            result.files++;
            result.bytes += destination.length();
        }
    }

    private static boolean copyVerifyAndDelete(File workspace, File source, File destination)
        throws IOException {
        File parent = destination.getParentFile();
        ensureDirectory(workspace, parent);

        long originalLength = source.length();
        long originalModified = source.lastModified();
        if (originalLength < 0L || destination.exists()) return false;

        // Use an exclusive, unpredictable temporary filename; never delete another SD file.
        File temporary = File.createTempFile(".termux-cache-offload-", ".tmp", parent);
        try {
            try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(source));
                 BufferedOutputStream output = new BufferedOutputStream(new FileOutputStream(temporary))) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                output.flush();
            }

            try (FileOutputStream sync = new FileOutputStream(temporary, true)) {
                sync.getFD().sync();
            }

            if (!temporary.setLastModified(originalModified) ||
                !source.exists() || source.length() != originalLength ||
                source.lastModified() != originalModified || temporary.length() != originalLength ||
                !sha256(source).equals(sha256(temporary))) return false;

            // Recheck canonical containment immediately before committing the destination.
            ensureInsideWorkspace(workspace, temporary);
            ensureInsideWorkspace(workspace, destination);
            if (destination.exists() || !temporary.renameTo(destination)) return false;

            if (!source.delete()) {
                destination.delete();
                return false;
            }
            return true;
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                int unsigned = value & 0xff;
                hex.append(Character.forDigit((unsigned >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(unsigned & 0xf, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is unavailable on this Android device.", impossible);
        }
    }

    private static boolean isSymbolicLink(File file) throws IOException {
        try {
            StructStat stat = Os.lstat(file.getAbsolutePath());
            return (stat.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFLNK;
        } catch (ErrnoException error) {
            throw new IOException("Could not safely inspect cache path: " + file.getName(), error);
        }
    }

    private static void ensureDirectory(File workspace, File directory) throws IOException {
        if (directory == null) throw new IOException("Invalid SD cache destination.");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Could not create SD cache directory: " + directory.getAbsolutePath());
        ensureInsideWorkspace(workspace, directory);
        if (!directory.canRead() || !directory.canWrite())
            throw new IOException("SD cache directory is not readable and writable.");
    }

    private static void ensureInsideWorkspace(File workspace, File candidate) throws IOException {
        String root = workspace.getCanonicalPath();
        String path = candidate.getCanonicalPath();
        if (!path.startsWith(root + File.separator))
            throw new IOException("Refusing to write outside the selected SD workspace.");
    }

    public static final class Result {
        public int files;
        public long bytes;
    }
}
