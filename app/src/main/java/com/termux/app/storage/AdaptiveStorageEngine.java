package com.termux.app.storage;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Event-driven, conservative storage tiering for regenerable package-manager caches.
 *
 * This is deliberately not a resident AI process. A shell prompt or settings change schedules
 * one short JobScheduler task. Only exact cache roots are eligible; HOME/PREFIX executables,
 * configuration, credentials, sessions, projects and arbitrary files are never moved.
 */
public final class AdaptiveStorageEngine {

    public static final String ACTION_TRIGGER = "com.termux.action.ADAPTIVE_STORAGE_TICK";
    public static final int JOB_ID = 8461;

    private static final String PREFS_NAME = "termux_adaptive_storage";
    private static final String KEY_LAST_SCHEDULED = "last_scheduled";
    private static final String KEY_LAST_COMPLETED = "last_completed";
    private static final long MIN_UNUSED_AGE_MS = TimeUnit.DAYS.toMillis(7);
    private static final long SCHEDULE_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(1);
    private static final long JOB_MIN_LATENCY_MS = 3000L;
    private static final long JOB_DEADLINE_MS = TimeUnit.MINUTES.toMillis(2);
    private static final long MAX_TREE_BYTES = 512L * 1024L * 1024L;
    private static final int MAX_TREE_FILES = 30000;
    private static final int BUFFER_SIZE = 64 * 1024;

    private static final CacheSpec[] CACHE_SPECS = {
        new CacheSpec(".npm/_cacache", "Termux-Cache/npm/_cacache", ".npm-cache-active"),
        new CacheSpec(".bun/install/cache", "Termux-Cache/bun/install-cache", ".bun-cache-active")
    };

    private AdaptiveStorageEngine() { }

    /** Schedule a one-shot audit. Nothing runs until a command or settings change calls this. */
    public static void schedule(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        String workspacePath = SdCardStorageManager.getWorkspacePath(app);
        if (workspacePath == null) return;

        File workspace = new File(workspacePath);
        if (!workspace.isDirectory() || !workspace.canRead() || !workspace.canWrite()) return;

        JobScheduler scheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;

        for (JobInfo pending : scheduler.getAllPendingJobs()) {
            if (pending.getId() == JOB_ID) return;
        }

        SharedPreferences preferences = preferences(app);
        long now = System.currentTimeMillis();
        long last = preferences.getLong(KEY_LAST_SCHEDULED, 0L);
        if (last > 0L && now >= last && now - last < SCHEDULE_COOLDOWN_MS) return;

        JobInfo job = new JobInfo.Builder(JOB_ID,
                new ComponentName(app, AdaptiveStorageEngineJobService.class))
            .setMinimumLatency(JOB_MIN_LATENCY_MS)
            .setOverrideDeadline(JOB_DEADLINE_MS)
            .build();

        if (scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) {
            preferences.edit().putLong(KEY_LAST_SCHEDULED, now).apply();
        }
    }

    public static void cancel(Context context) {
        if (context == null) return;
        JobScheduler scheduler = (JobScheduler) context.getApplicationContext()
            .getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) scheduler.cancel(JOB_ID);
    }

    static void recordCompleted(Context context) {
        preferences(context).edit().putLong(KEY_LAST_COMPLETED, System.currentTimeMillis()).apply();
    }

    public static long getLastCompleted(Context context) {
        return preferences(context).getLong(KEY_LAST_COMPLETED, 0L);
    }

    /**
     * Move only old npm and Bun package caches to the configured SD workspace.
     * The shell startup hook redirects these tools to the SD cache paths, so cache reads do not
     * require copying files back into HOME. If the SD card is unavailable, shell defaults remain
     * internal and the tools can regenerate their caches.
     */
    public static Result offloadInactiveCaches(Context context) throws IOException {
        if (context == null) throw new IOException("No application context.");
        String workspacePath = SdCardStorageManager.getWorkspacePath(context);
        if (workspacePath == null || !SdCardStorageManager.verifyConfiguredWorkspace(context))
            throw new IOException("The configured SD-card workspace is unavailable.");

        File home = TermuxConstants.TERMUX_HOME_DIR.getCanonicalFile();
        File workspace = new File(workspacePath).getCanonicalFile();
        File cacheRoot = safeChild(workspace, "Termux-Cache");
        ensureDirectory(cacheRoot);

        Set<String> openFiles = collectOpenFilePaths();
        long cutoffSeconds = (System.currentTimeMillis() - MIN_UNUSED_AGE_MS) / 1000L;
        Result result = new Result();

        for (CacheSpec spec : CACHE_SPECS) {
            if (Thread.currentThread().isInterrupted())
                throw new IOException("Adaptive Storage Engine task was interrupted.");
            File source = safeChild(home, spec.sourceRelativePath);
            File destination = safeChild(workspace, spec.destinationRelativePath);
            if (!source.isDirectory() || isSymlink(source)) continue;
            if (destination.exists()) continue;

            TreeSnapshot snapshot = inspectOldTree(source, cutoffSeconds, openFiles);
            if (snapshot == null || snapshot.files.isEmpty()) continue;

            File parent = destination.getParentFile();
            ensureDirectory(parent);
            long requiredBytes = snapshot.totalBytes + 16L * 1024L * 1024L;
            if (parent.getUsableSpace() < requiredBytes) continue;
            File staging = new File(parent,
                "." + destination.getName() + ".adaptive-stage-" + UUID.randomUUID());
            if (!staging.mkdirs())
                throw new IOException("Could not create a temporary SD cache staging folder.");

            boolean published = false;
            try {
                // Preserve empty cache directories as well as files, in parent-before-child order.
                List<String> directoryPaths = new ArrayList<>(snapshot.directories);
                java.util.Collections.sort(directoryPaths, (left, right) ->
                    Integer.compare(left.length(), right.length()));
                for (String relativeDirectory : directoryPaths)
                    ensureDirectory(safeChild(staging, relativeDirectory));

                for (FileSnapshot file : snapshot.files) {
                    if (Thread.currentThread().isInterrupted())
                        throw new IOException("Adaptive Storage Engine task was interrupted.");
                    copyAndVerify(source, staging, file);
                }

                // Re-check open descriptors and every source byte immediately before publication.
                if (hasOpenFileUnder(source, collectOpenFilePaths())) continue;
                if (!treeStillMatches(source, snapshot)) continue;
                if (destination.exists()) continue;
                if (!staging.renameTo(destination))
                    throw new IOException("Could not publish the verified SD cache directory.");
                published = true;

                // Re-resolve the full HOME path to detect a parent directory replaced by a symlink.
                File sourcePathAfterCopy = safeChild(home, spec.sourceRelativePath);
                // Re-check once more after publication to avoid unlinking a cache another shell opened.
                if (!sourcePathAfterCopy.getCanonicalPath().equals(source.getCanonicalPath()) ||
                    hasOpenFileUnder(source, collectOpenFilePaths()) ||
                    !treeStillMatches(source, snapshot)) {
                    result.duplicateTreesKept++;
                    continue;
                }

                // The destination is now a complete verified copy and can become authoritative.
                // Publish the marker before source cleanup so a partial cleanup never blocks SD use.
                writeActivationMarker(cacheRoot, spec);
                if (deleteSnapshotFiles(source, snapshot)) {
                    result.cacheTreesMoved++;
                    result.filesMoved += snapshot.files.size();
                    result.bytesMoved += snapshot.totalBytes;
                } else {
                    result.duplicateTreesKept++;
                }
            } finally {
                if (!published && staging.exists())
                    deleteTreeWithoutFollowingLinks(staging);
            }
        }

        return result;
    }

    private static void writeActivationMarker(File cacheRoot, CacheSpec spec) throws IOException {
        File marker = safeChild(cacheRoot, spec.markerFileName);
        if (marker.exists() && (isSymlink(marker) || !marker.isFile()))
            throw new IOException("Adaptive cache activation marker is not a regular managed file.");
        try (FileOutputStream output = new FileOutputStream(marker, false)) {
            output.write("adaptive-cache-v1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.getFD().sync();
        }
    }

    static String destinationForManagedCache(String sourceRelativePath) {
        for (CacheSpec spec : CACHE_SPECS) {
            if (spec.sourceRelativePath.equals(sourceRelativePath))
                return spec.destinationRelativePath;
        }
        return null;
    }

    static boolean isOldEnoughForOffload(long accessTimeSeconds, long modifiedTimeSeconds,
                                         long cutoffSeconds) {
        return accessTimeSeconds > 0L && modifiedTimeSeconds > 0L &&
            accessTimeSeconds < cutoffSeconds && modifiedTimeSeconds < cutoffSeconds;
    }

    private static TreeSnapshot inspectOldTree(File root, long cutoffSeconds,
                                               Set<String> openFiles) throws IOException {
        TreeSnapshot snapshot = new TreeSnapshot();
        if (!collectOldFiles(root, root, cutoffSeconds, openFiles, snapshot)) return null;
        if (snapshot.files.size() == 0 || snapshot.totalBytes > MAX_TREE_BYTES ||
            snapshot.files.size() > MAX_TREE_FILES) return null;
        return snapshot;
    }

    private static boolean collectOldFiles(File root, File current, long cutoffSeconds,
                                           Set<String> openFiles, TreeSnapshot snapshot)
        throws IOException {
        if (isSymlink(current)) return false;
        StructStat stat = lstat(current);
        int type = stat.st_mode & OsConstants.S_IFMT;

        if (type == OsConstants.S_IFDIR) {
            if (!current.equals(root)) {
                String rootPath = root.getCanonicalPath();
                String currentPath = current.getCanonicalPath();
                if (!currentPath.startsWith(rootPath + File.separator)) return false;
                snapshot.directories.add(currentPath.substring(rootPath.length() + 1));
            }
            File[] children = current.listFiles();
            if (children == null) return false;
            for (File child : children) {
                if (!collectOldFiles(root, child, cutoffSeconds, openFiles, snapshot)) return false;
                if (snapshot.totalBytes > MAX_TREE_BYTES ||
                    snapshot.files.size() > MAX_TREE_FILES) return false;
            }
            return true;
        }

        if (type != OsConstants.S_IFREG) return false;
        String canonicalPath = current.getCanonicalPath();
        if (openFiles.contains(canonicalPath)) return false;
        if (!isOldEnoughForOffload(stat.st_atime, stat.st_mtime, cutoffSeconds)) return false;

        String rootPath = root.getCanonicalPath();
        if (!canonicalPath.startsWith(rootPath + File.separator)) return false;
        String relative = canonicalPath.substring(rootPath.length() + 1);
        if (relative.isEmpty()) return false;

        long size = stat.st_size;
        if (size < 0L || snapshot.totalBytes + size > MAX_TREE_BYTES) return false;
        snapshot.files.add(new FileSnapshot(relative, size, current.lastModified()));
        snapshot.totalBytes += size;
        return true;
    }

    private static void copyAndVerify(File sourceRoot, File stagingRoot, FileSnapshot snapshot)
        throws IOException {
        File source = safeChild(sourceRoot, snapshot.relativePath);
        File destination = safeChild(stagingRoot, snapshot.relativePath);
        if (isSymlink(source) || !source.isFile() ||
            source.length() != snapshot.length ||
            source.lastModified() != snapshot.modifiedMillis) {
            throw new IOException("A cache file changed before it could be copied.");
        }

        ensureDirectory(destination.getParentFile());
        MessageDigest digest = newSha256();
        long copied = 0L;
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(source));
             FileOutputStream output = new FileOutputStream(destination, false)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted())
                    throw new IOException("Adaptive Storage Engine task was interrupted.");
                copied += count;
                if (copied > snapshot.length)
                    throw new IOException("A cache file grew while it was being copied.");
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
            output.flush();
            output.getFD().sync();
        }

        String copiedDigest = toHex(digest.digest());
        if (copied != snapshot.length || source.length() != snapshot.length ||
            source.lastModified() != snapshot.modifiedMillis ||
            !copiedDigest.equals(sha256(source)) ||
            !copiedDigest.equals(sha256(destination))) {
            throw new IOException("A cache file failed SHA-256 verification; source was retained.");
        }
        destination.setLastModified(snapshot.modifiedMillis);
        snapshot.sha256 = copiedDigest;
    }

    private static boolean treeStillMatches(File sourceRoot, TreeSnapshot snapshot) throws IOException {
        if (snapshot.files.isEmpty()) return false;
        Set<String> currentDirectories = new HashSet<>();
        Map<String, File> currentFiles = new HashMap<>();
        if (!collectCurrentTree(sourceRoot, sourceRoot, currentDirectories, currentFiles)) return false;
        if (!currentDirectories.equals(snapshot.directories) ||
            currentFiles.size() != snapshot.files.size()) return false;

        for (FileSnapshot expected : snapshot.files) {
            File source = currentFiles.get(expected.relativePath);
            if (source == null || isSymlink(source) || !source.isFile() ||
                source.length() != expected.length ||
                source.lastModified() != expected.modifiedMillis ||
                expected.sha256 == null ||
                !expected.sha256.equals(sha256(source))) return false;
        }
        return true;
    }

    /** Verify the whole source tree shape, not only the files seen during the first scan. */
    private static boolean collectCurrentTree(File root, File current,
                                              Set<String> directories,
                                              Map<String, File> files) throws IOException {
        if (isSymlink(current)) return false;
        StructStat stat = lstat(current);
        int type = stat.st_mode & OsConstants.S_IFMT;
        String rootPath = root.getCanonicalPath();
        String currentPath = current.getCanonicalPath();

        if (type == OsConstants.S_IFDIR) {
            if (!current.equals(root)) {
                if (!currentPath.startsWith(rootPath + File.separator)) return false;
                directories.add(currentPath.substring(rootPath.length() + 1));
            }
            File[] children = current.listFiles();
            if (children == null) return false;
            for (File child : children) {
                if (!collectCurrentTree(root, child, directories, files)) return false;
            }
            return true;
        }

        if (type != OsConstants.S_IFREG ||
            !currentPath.startsWith(rootPath + File.separator)) return false;
        String relative = currentPath.substring(rootPath.length() + 1);
        if (relative.isEmpty() || files.containsKey(relative)) return false;
        files.put(relative, current);
        return true;
    }

    private static Set<String> collectOpenFilePaths() throws IOException {
        File proc = new File("/proc");
        File[] processes = proc.listFiles((directory, name) -> name.matches("[0-9]+"));
        if (processes == null)
            throw new IOException("Cannot inspect process descriptors; cache files were not moved.");

        Set<String> openPaths = new HashSet<>();
        int ownUid = Process.myUid();
        for (File process : processes) {
            StructStat processStat;
            try {
                processStat = Os.stat(process.getAbsolutePath());
            } catch (ErrnoException ignored) {
                continue;
            }
            if (processStat.st_uid != ownUid) continue;

            File descriptorsDirectory = new File(process, "fd");
            if (!descriptorsDirectory.isDirectory() || !descriptorsDirectory.canRead()) continue;
            File[] descriptors = descriptorsDirectory.listFiles();
            if (descriptors == null) continue;
            for (File descriptor : descriptors) {
                try {
                    String target = Os.readlink(descriptor.getAbsolutePath());
                    if (target != null && target.startsWith("/")) {
                        try {
                            openPaths.add(new File(target).getCanonicalPath());
                        } catch (IOException ignored) {
                            // The descriptor may close while it is being inspected.
                        }
                    }
                } catch (ErrnoException ignored) {
                    // The descriptor may close while it is being inspected.
                }
            }
        }
        return openPaths;
    }

    private static boolean hasOpenFileUnder(File root, Set<String> openPaths) throws IOException {
        String rootPath = root.getCanonicalPath();
        for (String path : openPaths) {
            if (path.equals(rootPath) || path.startsWith(rootPath + File.separator)) return true;
        }
        return false;
    }

    /**
     * Delete only the exact files copied and verified. Files added or opened after the snapshot
     * are retained, rather than being swept up by a recursive directory delete.
     */
    private static boolean deleteSnapshotFiles(File sourceRoot, TreeSnapshot snapshot)
        throws IOException {
        boolean complete = true;
        Set<String> openFiles = collectOpenFilePaths();
        for (FileSnapshot expected : snapshot.files) {
            if (Thread.currentThread().isInterrupted())
                throw new IOException("Adaptive Storage Engine task was interrupted.");

            File source = safeChild(sourceRoot, expected.relativePath);
            if (!source.exists()) continue;
            if (isSymlink(source) || !source.isFile() ||
                source.length() != expected.length ||
                source.lastModified() != expected.modifiedMillis) {
                complete = false;
                continue;
            }

            String canonicalPath = source.getCanonicalPath();
            if (openFiles.contains(canonicalPath)) {
                complete = false;
                continue;
            }
            if (!expected.sha256.equals(sha256(source))) {
                complete = false;
                continue;
            }
            if (!source.delete()) complete = false;
        }

        List<String> directories = new ArrayList<>(snapshot.directories);
        java.util.Collections.sort(directories, (left, right) ->
            Integer.compare(right.split("/").length, left.split("/").length));
        for (String relativeDirectory : directories) {
            File directory = safeChild(sourceRoot, relativeDirectory);
            if (!directory.exists()) continue;
            if (isSymlink(directory) || !directory.isDirectory()) {
                complete = false;
                continue;
            }
            File[] children = directory.listFiles();
            if (children == null || children.length != 0) {
                // Preserve any new or unrecognized files created after the original snapshot.
                complete = false;
                continue;
            }
            if (!directory.delete()) complete = false;
        }

        if (sourceRoot.exists()) {
            File[] remaining = sourceRoot.listFiles();
            if (remaining != null && remaining.length == 0) sourceRoot.delete();
            else if (remaining == null || remaining.length > 0) complete = false;
        }
        return complete;
    }

    private static boolean deleteTreeWithoutFollowingLinks(File file) throws IOException {
        if (!file.exists()) return true;
        if (isSymlink(file)) return false;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return false;
            for (File child : children) {
                if (!deleteTreeWithoutFollowingLinks(child)) return false;
            }
        }
        return file.delete();
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (directory == null || isSymlink(directory))
            throw new IOException("Unsafe adaptive storage destination.");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Could not create SD cache directory.");
        if (!directory.canRead() || !directory.canWrite())
            throw new IOException("SD cache directory is not readable and writable.");
    }

    private static File safeChild(File root, String relativePath) throws IOException {
        if (relativePath == null || relativePath.startsWith("/") ||
            relativePath.indexOf((char) 92) >= 0)
            throw new IOException("Invalid adaptive storage relative path.");

        File absoluteRoot = root.getAbsoluteFile();
        if (isSymlink(absoluteRoot))
            throw new IOException("Adaptive storage root cannot be a symbolic link.");

        File cursor = absoluteRoot;
        for (String part : relativePath.split("/")) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part))
                throw new IOException("Unsafe adaptive storage path component.");
            cursor = new File(cursor, part);
            if (isSymlink(cursor))
                throw new IOException("Adaptive storage refuses symbolic links in managed paths.");
        }

        File canonicalRoot = absoluteRoot.getCanonicalFile();
        File candidate = cursor.getCanonicalFile();
        String rootPath = canonicalRoot.getPath();
        if (!candidate.getPath().startsWith(rootPath + File.separator))
            throw new IOException("Adaptive storage path escaped its permitted directory.");
        return candidate;
    }

    private static boolean isSymlink(File file) throws IOException {
        try {
            StructStat stat = Os.lstat(file.getAbsolutePath());
            return (stat.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFLNK;
        } catch (ErrnoException error) {
            if (error.errno == OsConstants.ENOENT || error.errno == OsConstants.ENOTDIR) return false;
            throw new IOException("Could not safely inspect an adaptive storage path.", error);
        }
    }

    private static StructStat lstat(File file) throws IOException {
        try {
            return Os.lstat(file.getAbsolutePath());
        } catch (ErrnoException error) {
            throw new IOException("Could not inspect a cache file safely.", error);
        }
    }

    private static String sha256(File file) throws IOException {
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file))) {
            MessageDigest digest = newSha256();
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            return toHex(digest.digest());
        }
    }

    private static MessageDigest newSha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable.", error);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int valueInt = value & 0xff;
            result.append(Character.forDigit(valueInt >>> 4, 16));
            result.append(Character.forDigit(valueInt & 0x0f, 16));
        }
        return result.toString();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static final class CacheSpec {
        final String sourceRelativePath;
        final String destinationRelativePath;
        final String markerFileName;

        CacheSpec(String source, String destination, String marker) {
            sourceRelativePath = source;
            destinationRelativePath = destination;
            markerFileName = marker;
        }
    }

    private static final class TreeSnapshot {
        final List<FileSnapshot> files = new ArrayList<>();
        final Set<String> directories = new HashSet<>();
        long totalBytes;
    }

    private static final class FileSnapshot {
        final String relativePath;
        final long length;
        final long modifiedMillis;
        String sha256;

        FileSnapshot(String relativePath, long length, long modifiedMillis) {
            this.relativePath = relativePath;
            this.length = length;
            this.modifiedMillis = modifiedMillis;
        }
    }

    public static final class Result {
        public int cacheTreesMoved;
        public int filesMoved;
        public int duplicateTreesKept;
        public long bytesMoved;

        public String toSummary() {
            return "Adaptive Storage Engine: " + cacheTreesMoved + " cache tree(s), " +
                filesMoved + " file(s), " + bytesMoved + " byte(s) tiered to SD. " +
                duplicateTreesKept + " duplicate source tree(s) were retained safely.";
        }
    }
}
