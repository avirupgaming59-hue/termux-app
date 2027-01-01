package com.termux.app.storage;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Removes only abandoned, app-owned temporary files produced by the font installer.
 * User fonts, downloaded packages, projects and other cache content are never touched.
 */
public final class TermuxTemporaryStorageManager {

    private static final long STALE_AGE_MS = 6L * 60L * 60L * 1000L;
    private static final Pattern DOWNLOAD_PATTERN =
        Pattern.compile("prime-font-[0-9a-fA-F-]{36}\\.(?:zip|font)");
    private static final Pattern CANDIDATE_PATTERN =
        Pattern.compile("prime-nerd-font-[A-Za-z0-9_-]+\\.tmp");
    private static final Pattern STAGED_PATTERN =
        Pattern.compile("prime-font-stage-[A-Za-z0-9_-]+\\.tmp");

    private TermuxTemporaryStorageManager() { }

    /**
     * Cleans installer files left by a killed process. Files younger than six hours are
     * deliberately retained so an in-progress download or extraction is never interrupted.
     */
    public static long cleanupStaleFontInstallerFiles(Context context) {
        if (context == null) return 0L;
        try {
            File cacheDirectory = context.getApplicationContext().getCacheDir().getCanonicalFile();
            if (!cacheDirectory.isDirectory() || isSymlink(cacheDirectory)) return 0L;

            File[] children = cacheDirectory.listFiles();
            if (children == null) return 0L;

            long cutoff = System.currentTimeMillis() - STALE_AGE_MS;
            long bytesFreed = 0L;
            for (File child : children) {
                if (!isManagedFontCacheFileName(child.getName())) continue;
                if (!isRegularNonSymlink(child)) continue;
                File canonical = child.getCanonicalFile();
                if (!cacheDirectory.equals(canonical.getParentFile())) continue;

                long modified = child.lastModified();
                if (modified <= 0L || modified > cutoff) continue;

                long length = child.length();
                if (child.delete()) bytesFreed += length;
            }
            return bytesFreed;
        } catch (IOException | SecurityException ignored) {
            // Cleanup is best-effort and must never block a normal Termux startup or font install.
            return 0L;
        }
    }

    /** Remove only abandoned image-import staging files left by an interrupted appearance import. */
    public static long cleanupStaleAppearanceImportFiles(Context context) {
        if (context == null) return 0L;
        try {
            File directory = new File(context.getApplicationContext().getFilesDir(),
                "terminal-background").getCanonicalFile();
            if (!directory.isDirectory() || isSymlink(directory)) return 0L;
            long cutoff = System.currentTimeMillis() - STALE_AGE_MS;
            long bytesFreed = 0L;
            for (String name : new String[] {"background.import", "background.converted"}) {
                File file = new File(directory, name);
                if (!isRegularNonSymlink(file) || !directory.equals(file.getCanonicalFile().getParentFile()))
                    continue;
                long modified = file.lastModified();
                if (modified <= 0L || modified > cutoff) continue;
                long length = file.length();
                if (file.delete()) bytesFreed += length;
            }
            return bytesFreed;
        } catch (IOException | SecurityException ignored) {
            return 0L;
        }
    }

    static boolean isManagedFontCacheFileName(String name) {
        return name != null && (DOWNLOAD_PATTERN.matcher(name).matches()
            || CANDIDATE_PATTERN.matcher(name).matches()
            || STAGED_PATTERN.matcher(name).matches());
    }

    private static boolean isRegularNonSymlink(File file) {
        try {
            StructStat stat = Os.lstat(file.getAbsolutePath());
            return (stat.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFREG;
        } catch (ErrnoException | SecurityException error) {
            return false;
        }
    }

    private static boolean isSymlink(File file) {
        try {
            StructStat stat = Os.lstat(file.getAbsolutePath());
            return (stat.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFLNK;
        } catch (ErrnoException error) {
            return error.errno != OsConstants.ENOENT && error.errno != OsConstants.ENOTDIR;
        } catch (SecurityException error) {
            return true;
        }
    }
}
