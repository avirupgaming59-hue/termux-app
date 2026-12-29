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
        ensureDirectory(new File(cacheRoot, "xdg"));
        ensureDirectory(new File(cacheRoot, "npm"));
        ensureDirectory(new File(cacheRoot, "bun"));

        File home = TermuxConstants.TERMUX_HOME_DIR;
        long cutoff = System.currentTimeMillis() - MINIMUM_AGE_MILLIS;
        Result result = new Result();

        transferTree(new File(home, ".cache"), new File(cacheRoot, "xdg"), cutoff, result);
        transferTree(new File(home, ".npm"), new File(cacheRoot, "npm"), cutoff, result);
        transferTree(new File(home, ".bun/install/cache"), new File(cacheRoot, "bun"), cutoff, result);

        return result;
    }

    private static void transferTree(File source, File destination, long cutoff, Result result)
        throws IOException {
        if (!source.exists() || isSymbolicLink(source)) return;

        if (source.isDirectory()) {
            File[] children = source.listFiles();
            if (children == null) return;
            for (File child : children) {
                transferTree(child, new File(destination, child.getName()), cutoff, result);
            }
            return;
        }

        if (!source.isFile() || source.lastModified() <= 0L ||
            source.lastModified() > cutoff || isSymbolicLink(source)) return;

        if (copyVerifyAndDelete(source, destination)) {
            result.files++;
            result.bytes += destination.length();
        }
    }

    private static boolean copyVerifyAndDelete(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        ensureDirectory(parent);

        long originalLength = source.length();
        long originalModified = source.lastModified();
        if (originalLength < 0L || destination.exists()) return false;

        File temporary = new File(parent, destination.getName() + ".termux-offload.tmp");
        if (temporary.exists() && !temporary.delete()) return false;

        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(source));
             BufferedOutputStream output = new BufferedOutputStream(new FileOutputStream(temporary))) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            output.flush();
        } catch (IOException error) {
            temporary.delete();
            throw error;
        }

        try (FileOutputStream sync = new FileOutputStream(temporary, true)) {
            sync.getFD().sync();
        }

        if (!source.exists() || source.length() != originalLength ||
            source.lastModified() != originalModified || temporary.length() != originalLength ||
            !sha256(source).equals(sha256(temporary))) {
            temporary.delete();
            return false;
        }

        if (!temporary.renameTo(destination)) {
            temporary.delete();
            return false;
        }

        if (!source.delete()) {
            destination.delete();
            return false;
        }
        return true;
    }

    private static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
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

    private static void ensureDirectory(File directory) throws IOException {
        if (directory == null) throw new IOException("Invalid SD cache destination.");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Could not create SD cache directory: " + directory.getAbsolutePath());
        if (!directory.canRead() || !directory.canWrite())
            throw new IOException("SD cache directory is not readable and writable.");
    }

    public static final class Result {
        public int files;
        public long bytes;
    }
}
