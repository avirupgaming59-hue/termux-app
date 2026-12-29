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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Conservative cache-only cleaner.
 *
 * It never scans or deletes project files, shell configuration, credentials, package binaries,
 * bootstrap files, or arbitrary user documents. A same-volume verified ZIP backup is created
 * before an old cache file is removed. No cache is transferred between internal storage and SD.
 */
public final class StorageCleanerManager {
    private static final long MINIMUM_UNUSED_AGE_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;
    private static final long MAX_SOURCE_BYTES_PER_CACHE = 24L * 1024L * 1024L;
    private static final long MAX_BACKUP_BYTES_PER_VOLUME = 64L * 1024L * 1024L;
    private static final int MAX_FILES_PER_CACHE = 1000;
    private static final int BUFFER_SIZE = 32 * 1024;

    private StorageCleanerManager() {}

    public static Result cleanKnownCaches(Context context) throws IOException {
        if (context == null) throw new IOException("No application context.");
        if (!StorageCleanerScheduler.isEnabled(context))
            throw new IOException("Automatic Storage Cleaner is OFF.");

        Result result = new Result();
        Set<String> openFiles = collectOpenFilePaths();
        File home = TermuxConstants.TERMUX_HOME_DIR.getCanonicalFile();
        File prefix = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH)
            .getCanonicalFile().getParentFile();
        File internalBackup = new File(home, ".termux-storage-cleaner/backups");
        long cutoff = System.currentTimeMillis() - MINIMUM_UNUSED_AGE_MS;

        cleanCacheRoot(context, home, new File(home, ".cache"), internalBackup, cutoff, result, openFiles);
        cleanCacheRoot(context, home, new File(home, ".npm/_cacache"), internalBackup, cutoff, result, openFiles);
        cleanCacheRoot(context, home, new File(home, ".bun/install/cache"), internalBackup, cutoff, result, openFiles);

        if (prefix != null) {
            File aptArchives = new File(prefix, "var/cache/apt/archives");
            File prefixBackup = new File(prefix, "var/cache/termux-storage-cleaner/backups");
            cleanAptArchiveCache(context, prefix, aptArchives, prefixBackup, cutoff, result, openFiles);
        }

        String workspacePath = SdCardStorageManager.getWorkspacePath(context);
        if (workspacePath != null && SdCardStorageManager.verifyConfiguredWorkspace(context)) {
            File workspace = new File(workspacePath).getCanonicalFile();
            File oldManagedCache = new File(workspace, "Termux-Cache");
            File sdBackup = new File(workspace, "Backups/StorageCleaner");
            cleanCacheRoot(context, workspace, oldManagedCache, sdBackup, cutoff, result, openFiles);
        }

        return result;
    }

    private static void cleanAptArchiveCache(Context context, File volumeRoot, File cacheRoot,
                                             File backupDir, long cutoff, Result result,
                                             Set<String> openFiles) throws IOException {
        ensureEnabled(context);
        if (!cacheRoot.isDirectory() || isSymlink(cacheRoot)) return;
        ensureInside(volumeRoot, cacheRoot);
        List<Candidate> candidates = new ArrayList<>();
        File[] files = cacheRoot.listFiles();
        if (files == null) return;

        long bytes = 0L;
        for (File file : files) {
            String name = file.getName();
            if (!(name.endsWith(".deb") || name.endsWith(".deb.partial") ||
                name.endsWith(".partial"))) continue;
            if (candidates.size() >= MAX_FILES_PER_CACHE) break;
            Candidate candidate = candidateIfUnused(volumeRoot, cacheRoot, file, cutoff, openFiles);
            if (candidate == null || candidate.size > MAX_FILE_BYTES ||
                bytes + candidate.size > MAX_SOURCE_BYTES_PER_CACHE) continue;
            candidates.add(candidate);
            bytes += candidate.size;
        }
        backupThenDelete(context, volumeRoot, cacheRoot, backupDir, candidates, result);
    }

    private static void cleanCacheRoot(Context context, File volumeRoot, File cacheRoot,
                                       File backupDir, long cutoff, Result result,
                                       Set<String> openFiles) throws IOException {
        ensureEnabled(context);
        if (!cacheRoot.isDirectory() || isSymlink(cacheRoot)) return;
        ensureInside(volumeRoot, cacheRoot);
        List<Candidate> candidates = new ArrayList<>();
        long[] bytes = {0L};
        collectCacheFiles(context, volumeRoot, cacheRoot, cacheRoot, cutoff, candidates, bytes, openFiles);
        backupThenDelete(context, volumeRoot, cacheRoot, backupDir, candidates, result);
    }

    private static void collectCacheFiles(Context context, File volumeRoot, File cacheRoot,
                                          File current, long cutoff, List<Candidate> candidates,
                                          long[] bytes, Set<String> openFiles) throws IOException {
        ensureEnabled(context);
        if (candidates.size() >= MAX_FILES_PER_CACHE ||
            bytes[0] >= MAX_SOURCE_BYTES_PER_CACHE || isSymlink(current)) return;
        ensureInside(volumeRoot, current);

        if (current.isDirectory()) {
            File[] children = current.listFiles();
            if (children == null) return;
            for (File child : children) {
                if (candidates.size() >= MAX_FILES_PER_CACHE ||
                    bytes[0] >= MAX_SOURCE_BYTES_PER_CACHE) break;
                collectCacheFiles(context, volumeRoot, cacheRoot, child, cutoff, candidates, bytes, openFiles);
            }
            return;
        }

        Candidate candidate = candidateIfUnused(volumeRoot, cacheRoot, current, cutoff, openFiles);
        if (candidate == null || candidate.size > MAX_FILE_BYTES ||
            bytes[0] + candidate.size > MAX_SOURCE_BYTES_PER_CACHE) return;
        candidates.add(candidate);
        bytes[0] += candidate.size;
    }

    /**
     * A file is a candidate only inside an explicit cache directory, when both its modification
     * and last-access times are at least seven days old. If Android does not expose a useful
     * access time, the file is skipped rather than guessed to be unused.
     */
    private static Candidate candidateIfUnused(File volumeRoot, File cacheRoot, File file,
                                                 long cutoff, Set<String> openFiles) throws IOException {
        if (isSymlink(file) || !file.isFile()) return null;
        ensureInside(volumeRoot, file);
        StructStat stat = stat(file);
        if (stat == null || (stat.st_mode & OsConstants.S_IFMT) != OsConstants.S_IFREG)
            return null;

        long modified = stat.st_mtime * 1000L;
        long accessed = stat.st_atime * 1000L;
        long size = stat.st_size;
        if (size <= 0L || modified <= 0L || accessed <= 0L ||
            modified > cutoff || accessed > cutoff) return null;

        String rootPath = cacheRoot.getCanonicalPath();
        String filePath = file.getCanonicalPath();
        if (openFiles.contains(filePath)) return null;
        if (!filePath.startsWith(rootPath + File.separator)) return null;
        String relative = filePath.substring(rootPath.length() + 1);
        if (relative.length() == 0) return null;
        return new Candidate(file, relative, size, file.lastModified());
    }

    private static void backupThenDelete(Context context, File volumeRoot, File cacheRoot,
                                          File backupDir, List<Candidate> candidates, Result result)
        throws IOException {
        ensureEnabled(context);
        if (candidates.isEmpty()) return;
        ensureDirectory(volumeRoot, backupDir);
        if (directorySize(backupDir) >= MAX_BACKUP_BYTES_PER_VOLUME) {
            result.skippedBackups++;
            return;
        }

        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
            .format(new Date());
        File archive = new File(backupDir,
            "cache-backup-" + stamp + "-" + safeName(cacheRoot.getName()) + ".zip");
        File temporary = new File(backupDir, "." + archive.getName() + ".tmp");
        if (temporary.exists() || archive.exists()) {
            result.skippedBackups++;
            return;
        }

        long originalBytes = 0L;
        for (Candidate candidate : candidates) originalBytes += candidate.size;
        if (directorySize(backupDir) + MAX_SOURCE_BYTES_PER_CACHE >
            MAX_BACKUP_BYTES_PER_VOLUME && originalBytes > MAX_SOURCE_BYTES_PER_CACHE / 2) {
            result.skippedBackups++;
            return;
        }

        try {
            writeVerifiedArchive(context, temporary, cacheRoot, candidates);
            if (!temporary.renameTo(archive))
                throw new IOException("Could not finalize the cache backup archive.");
            if (archive.length() == 0L ||
                directorySize(backupDir) > MAX_BACKUP_BYTES_PER_VOLUME) {
                archive.delete();
                result.skippedBackups++;
                return;
            }

            // Refresh the open-file list immediately before deletion so a cache opened while
            // the backup was written is never removed.
            Set<String> openAfterBackup = collectOpenFilePaths();
            List<Candidate> deleted = new ArrayList<>();
            for (Candidate candidate : candidates) {
                ensureEnabled(context);
                if (openAfterBackup.contains(candidate.file.getCanonicalPath())) continue;
                if (!isSameUnchangedFile(candidate)) continue;
                if (!sha256(candidate.file).equals(candidate.sha256)) continue;
                if (candidate.file.delete()) {
                    deleted.add(candidate);
                    result.bytesFreed += candidate.size;
                    result.filesDeleted++;
                }
            }

            if (deleted.isEmpty()) {
                archive.delete();
                result.skippedBackups++;
            } else {
                result.backupsCreated++;
                result.backupBytes += archive.length();
                result.filesBackedUp += deleted.size();
            }
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static void writeVerifiedArchive(Context context, File archive, File cacheRoot,
                                              List<Candidate> candidates) throws IOException {
        try (FileOutputStream raw = new FileOutputStream(archive, false);
             ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(raw))) {
            zip.setLevel(9);
            byte[] buffer = new byte[BUFFER_SIZE];
            for (Candidate candidate : candidates) {
                ensureEnabled(context);
                if (!isSameUnchangedFile(candidate))
                    throw new IOException("A cache file changed during backup; no files were deleted.");
                ZipEntry entry = new ZipEntry(candidate.relativePath.replace(File.separatorChar, '/'));
                entry.setTime(candidate.modified);
                candidate.sha256 = sha256(candidate.file);
                zip.putNextEntry(entry);
                try (BufferedInputStream input = new BufferedInputStream(
                        new FileInputStream(candidate.file))) {
                    int read;
                    while ((read = input.read(buffer)) != -1) zip.write(buffer, 0, read);
                }
                zip.closeEntry();
                if (!sha256(candidate.file).equals(candidate.sha256))
                    throw new IOException("A cache file changed while its backup was being written.");
            }
            zip.finish();
            zip.flush();
            raw.getFD().sync();
        }

        verifyArchive(archive, cacheRoot, candidates);
    }

    private static void verifyArchive(File archive, File cacheRoot,
                                      List<Candidate> candidates) throws IOException {
        if (archive.length() <= 0L) throw new IOException("The cache backup archive is empty.");
        long originalBytes = 0L;
        for (Candidate candidate : candidates) originalBytes += candidate.size;
        if (archive.length() >= originalBytes)
            throw new IOException("Backup would not save storage; the source cache files were kept.");

        try (ZipFile zip = new ZipFile(archive)) {
            if (zip.size() != candidates.size())
                throw new IOException("Cache backup entry count did not match.");
            byte[] buffer = new byte[BUFFER_SIZE];
            for (Candidate candidate : candidates) {
                String entryName = candidate.relativePath.replace(File.separatorChar, '/');
                ZipEntry entry = zip.getEntry(entryName);
                if (entry == null || entry.getSize() != candidate.size)
                    throw new IOException("Cache backup is missing a file: " + entryName);
                String actual;
                try (java.io.InputStream input = zip.getInputStream(entry)) {
                    actual = sha256(input, buffer);
                }
                if (candidate.sha256 == null || !actual.equals(candidate.sha256))
                    throw new IOException("Cache backup verification failed: " + entryName);
            }
        }
    }

    private static boolean isSameUnchangedFile(Candidate candidate) throws IOException {
        if (isSymlink(candidate.file) || !candidate.file.isFile() ||
            candidate.file.length() != candidate.size ||
            candidate.file.lastModified() != candidate.modified) return false;
        return true;
    }

    private static String sha256(File file) throws IOException {
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file))) {
            return sha256(input, new byte[BUFFER_SIZE]);
        }
    }

    private static String sha256(java.io.InputStream input, byte[] buffer) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                int n = value & 0xff;
                hex.append(Character.forDigit((n >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(n & 0xf, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is unavailable.", impossible);
        }
    }

    /**
     * Inspect readable process file descriptors. If /proc cannot be inspected at all,
     * abort the cleanup rather than guessing that any cache file is unused.
     */
    private static Set<String> collectOpenFilePaths() throws IOException {
        File proc = new File("/proc");
        File[] processes = proc.listFiles((directory, name) -> name.matches("[0-9]+"));
        if (processes == null)
            throw new IOException("Cannot inspect the process table; no cache files were removed.");

        Set<String> openPaths = new HashSet<>();
        for (File process : processes) {
            File fdDirectory = new File(process, "fd");
            if (!fdDirectory.isDirectory() || !fdDirectory.canRead()) continue;
            File[] descriptors = fdDirectory.listFiles();
            if (descriptors == null) continue;
            for (File descriptor : descriptors) {
                try {
                    String target = Os.readlink(descriptor.getAbsolutePath());
                    if (target == null || !target.startsWith("/")) continue;
                    try {
                        openPaths.add(new File(target).getCanonicalPath());
                    } catch (IOException ignored) {
                        // Ignore a descriptor that disappears or changes while it is being inspected.
                    }
                } catch (ErrnoException ignored) {
                    // The process closed this descriptor during inspection.
                }
            }
        }
        return openPaths;
    }

    private static void ensureEnabled(Context context) throws IOException {
        if (!StorageCleanerScheduler.isEnabled(context))
            throw new IOException("Storage Cleaner was switched OFF; cleanup stopped.");
    }

    private static StructStat stat(File file) {
        try {
            return Os.stat(file.getAbsolutePath());
        } catch (ErrnoException error) {
            return null;
        }
    }

    private static boolean isSymlink(File file) {
        try {
            StructStat stat = Os.lstat(file.getAbsolutePath());
            return (stat.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFLNK;
        } catch (ErrnoException error) {
            // A not-yet-created path is not a symlink. Other inspection failures are unsafe.
            return error.errno != OsConstants.ENOENT && error.errno != OsConstants.ENOTDIR;
        }
    }

    private static void ensureDirectory(File volumeRoot, File directory) throws IOException {
        if (isSymlink(directory))
            throw new IOException("Refusing to use a symbolic-link backup directory.");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Could not create backup directory: " + directory.getAbsolutePath());
        ensureInside(volumeRoot, directory);
        if (!directory.canRead() || !directory.canWrite())
            throw new IOException("Backup directory is not readable and writable.");
    }

    private static void ensureInside(File volumeRoot, File candidate) throws IOException {
        String root = volumeRoot.getCanonicalPath();
        File current = candidate.getAbsoluteFile();
        while (current != null) {
            if (isSymlink(current))
                throw new IOException("Refusing to follow a symbolic link in a cache or backup path.");
            if (current.getCanonicalPath().equals(root)) return;
            current = current.getParentFile();
        }
        throw new IOException("Refusing to access a path outside its storage volume.");
    }

    private static long directorySize(File directory) {
        if (directory == null || !directory.isDirectory() || isSymlink(directory)) return 0L;
        long total = 0L;
        File[] files = directory.listFiles();
        if (files == null) return 0L;
        for (File file : files) {
            if (isSymlink(file)) continue;
            if (file.isFile()) total += file.length();
            else if (file.isDirectory()) total += directorySize(file);
        }
        return total;
    }

    private static String safeName(String value) {
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    public static final class Result {
        public int filesDeleted;
        public int filesBackedUp;
        public int backupsCreated;
        public int skippedBackups;
        public long bytesFreed;
        public long backupBytes;

        public String toSummary() {
            return "Safe cache cleanup complete: " + filesDeleted + " cache files removed after " +
                filesBackedUp + " files were backed up and verified. Freed " +
                formatBytes(bytesFreed) + "; kept " + backupsCreated +
                " backup archive(s) (" + formatBytes(backupBytes) +
                "). Skipped groups: " + skippedBackups +
                ". Only known cache folders were considered; projects and user files were untouched.";
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

    private static final class Candidate {
        final File file;
        final String relativePath;
        final long size;
        final long modified;
        String sha256;

        Candidate(File file, String relativePath, long size, long modified) {
            this.file = file;
            this.relativePath = relativePath;
            this.size = size;
            this.modified = modified;
        }
    }
}
