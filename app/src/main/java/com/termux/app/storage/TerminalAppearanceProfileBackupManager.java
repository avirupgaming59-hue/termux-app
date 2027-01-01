package com.termux.app.storage;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;

import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Reinstall-safe backup for the user's Termux display name and appearance profile.
 *
 * Only the appearance configuration managed by this app is copied to shared storage.
 * Shell startup files containing arbitrary user commands are deliberately not copied.
 */
public final class TerminalAppearanceProfileBackupManager {

    private static final String PRIVATE_PREFS = "termux_appearance_profile";
    private static final String PRIVATE_PROFILE = "profile_blob";
    private static final String PUBLIC_FOLDER = "Termux/AppearanceBackup";
    private static final String PROFILE_FILE = "profile.properties";
    private static final String KEY_LAST_SHARED_ASSET_BACKUP = "last_shared_asset_backup";
    private static final long MAX_PROFILE_FILE_BYTES = 64L * 1024L * 1024L;
    private static final long AUTOMATIC_REFRESH_INTERVAL_MS = 10L * 60L * 1000L;

    private TerminalAppearanceProfileBackupManager() {}

    /** Android 11+ requires the user to grant the app's all-files access special permission. */
    public static boolean hasSharedStorageAccess(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /**
     * Saves the profile privately for normal app restarts and to shared storage when permission
     * is available. Returns false only when shared-storage persistence is not enabled.
     */
    public static boolean saveProfile(Context context, Properties profile) throws IOException {
        if (profile == null) throw new IOException("The appearance profile is missing.");
        savePrivateProfile(context, profile);
        if (!hasSharedStorageAccess(context)) return false;

        File directory = getBackupDirectory();
        ensureDirectory(directory);

        // Copy assets first. Publishing profile.properties last makes it the commit marker
        // for a complete backup rather than exposing a half-written profile.
        copyAppearanceAssetsToBackup(directory);
        writePropertiesAtomically(new File(directory, PROFILE_FILE), profile);
        markSharedAssetsCurrent(context);
        return true;
    }

    /** Force a backup refresh after a user changes an appearance asset. */
    public static boolean refreshAssets(Context context) throws IOException {
        if (!hasSharedStorageAccess(context)) return false;
        Properties profile = loadProfile(context);
        if (profile == null) return false;
        return saveProfile(context, profile);
    }

    /**
     * Refresh automatically only when the shared copy is stale. This prevents every Activity
     * resume from re-copying large fonts and wallpaper videos to shared storage.
     */
    public static boolean refreshAssetsIfStale(Context context) throws IOException {
        if (!hasSharedStorageAccess(context)) return false;
        long now = System.currentTimeMillis();
        long last = context.getSharedPreferences(PRIVATE_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_SHARED_ASSET_BACKUP, 0L);
        if (last > 0L && now >= last && now - last < AUTOMATIC_REFRESH_INTERVAL_MS)
            return false;

        Properties profile = loadProfile(context);
        if (profile == null) return false;
        return saveProfile(context, profile);
    }

    private static void markSharedAssetsCurrent(Context context) {
        context.getSharedPreferences(PRIVATE_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_SHARED_ASSET_BACKUP, System.currentTimeMillis()).apply();
    }

    /** Returns the private profile, or the shared-storage profile after a reinstall. */
    public static Properties loadProfile(Context context) {
        Properties local = loadPrivateProfile(context);
        if (local != null) return local;
        if (!hasSharedStorageAccess(context)) return null;
        try {
            return loadExternalProfile();
        } catch (IOException ignored) {
            return null;
        }
    }

    /**
     * Restore a shared profile once, on a fresh HOME with no display-name marker.
     * The display-name file is also the tombstone: an intentionally cleared empty file
     * prevents an old external backup from restoring the deleted name.
     */
    public static boolean restoreIfNeeded(Context context) throws IOException {
        File home = TermuxConstants.TERMUX_HOME_DIR;
        File displayNameFile = new File(home, ".termux_user");
        if (displayNameFile.exists() || !hasSharedStorageAccess(context)) return false;

        Properties profile = loadExternalProfile();
        if (profile == null) return false;

        String displayName = TerminalAppearanceManager.validateDisplayName(
            profile.getProperty("displayName", ""));
        String theme = validChoice(profile, "themeId", TerminalAppearanceManager.getThemeIds(), "tokyo-night");
        String cursor = validChoice(profile, "cursor", new String[] {"block", "bar", "underline"}, "block");
        String keys = validChoice(profile, "keys", new String[] {"single", "compact", "navigation"}, "single");
        String keyStyle = validChoice(profile, "keyStyle",
            new String[] {"default", "arrows-only", "arrows-all", "all", "none"}, "default");
        String banner = validChoice(profile, "banner", new String[] {"box", "minimal", "cyber"}, "box");
        String promptStyle = validChoice(profile, "promptStyle",
            new String[] {"classic", "minimal", "compact", "powerline"}, "classic");
        String promptIcon = profile.getProperty("promptIcon", "❯");
        String promptFrame = validChoice(profile, "promptFrame",
            new String[] {"rounded", "minimal", "heavy", "dots"}, "rounded");
        String artId = validChoice(profile, "artId", TerminalCustomizationManager.getAsciiIds(), "minimal");
        boolean blink = Boolean.parseBoolean(profile.getProperty("blink", "false"));
        boolean dashboard = Boolean.parseBoolean(profile.getProperty("dashboard", "true"));

        // Validate and regenerate app-managed shell hooks rather than restoring arbitrary
        // .bashrc/.zshrc scripts from public shared storage.
        TerminalAppearanceManager.apply(theme, cursor, blink, keys, keyStyle, displayName, banner);
        TerminalCustomizationManager.applyOptions(displayName, promptStyle, promptIcon,
            promptFrame, artId, dashboard);

        // Restore only the selected appearance assets and properties.
        copyAppearanceAssetsToHome(getBackupDirectory());
        TerminalWallpaperController.saveSettings(context,
            parseInt(profile.getProperty("wallpaperDim"), TerminalWallpaperController.DEFAULT_DIM_PERCENT),
            Boolean.parseBoolean(profile.getProperty("wallpaperShowWhole", "true")));

        savePrivateProfile(context, profile);
        markSharedAssetsCurrent(context);
        return true;
    }

    /** Delete the reinstall backup and the private UI profile. */
    public static boolean deleteProfile(Context context) throws IOException {
        context.getSharedPreferences(PRIVATE_PREFS, Context.MODE_PRIVATE)
            .edit().remove(PRIVATE_PROFILE).remove(KEY_LAST_SHARED_ASSET_BACKUP).commit();

        if (!hasSharedStorageAccess(context)) return false;
        deleteTree(getBackupDirectory());
        return true;
    }

    private static String validChoice(Properties properties, String key,
                                      String[] choices, String fallback) {
        String value = properties.getProperty(key, fallback);
        for (String choice : choices) if (choice.equals(value)) return value;
        return fallback;
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void savePrivateProfile(Context context, Properties profile) throws IOException {
        StringWriter writer = new StringWriter();
        profile.store(writer, "Termux appearance profile");
        boolean saved = context.getSharedPreferences(PRIVATE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(PRIVATE_PROFILE, writer.toString()).commit();
        if (!saved) throw new IOException("Could not persist the appearance profile on this install.");
    }

    private static Properties loadPrivateProfile(Context context) {
        String raw = context.getSharedPreferences(PRIVATE_PREFS, Context.MODE_PRIVATE)
            .getString(PRIVATE_PROFILE, null);
        if (raw == null || raw.isEmpty()) return null;
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(raw));
            return properties;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static Properties loadExternalProfile() throws IOException {
        File profileFile = new File(getBackupDirectory(), PROFILE_FILE);
        if (!profileFile.isFile() || profileFile.length() > 128 * 1024L) return null;
        Properties properties = new Properties();
        try (FileInputStream input = new FileInputStream(profileFile)) {
            properties.load(input);
        }
        return properties;
    }

    private static File getBackupDirectory() throws IOException {
        File externalRoot = Environment.getExternalStorageDirectory().getCanonicalFile();
        File directory = new File(externalRoot, PUBLIC_FOLDER).getCanonicalFile();
        String rootPath = externalRoot.getPath();
        if (!directory.getPath().startsWith(rootPath + File.separator))
            throw new IOException("The appearance backup path is outside shared storage.");
        return directory;
    }

    private static Map<String, File> getAppearanceAssets() {
        File home = TermuxConstants.TERMUX_HOME_DIR;
        File config = new File(home, ".termux");
        Map<String, File> files = new LinkedHashMap<>();
        files.put("home/display-name.txt", new File(home, ".termux_user"));
        files.put("termux/termux.properties", new File(config, "termux.properties"));
        files.put("termux/colors.properties", new File(config, "colors.properties"));
        files.put("termux/font.ttf", new File(config, "font.ttf"));
        files.put("termux/background.jpeg", new File(config, "background.jpeg"));
        files.put("termux/background-video.mp4", new File(config, "background-video.mp4"));
        files.put("termux/current_art.txt", new File(config, "current_art.txt"));
        files.put("termux/motd.sh", new File(config, "motd.sh"));
        files.put("termux/appearance.sh", new File(config, "appearance.sh"));
        files.put("termux/ascii/imported.txt", new File(config, "ascii/imported.txt"));
        return files;
    }

    private static void copyAppearanceAssetsToBackup(File backupDirectory) throws IOException {
        for (Map.Entry<String, File> entry : getAppearanceAssets().entrySet()) {
            File destination = safeChild(backupDirectory, "files/" + entry.getKey());
            File source = entry.getValue();
            if (source.isFile()) {
                if (filesHaveSameContent(source, destination)) {
                    // Avoid rewriting large images/fonts just because a small setting changed.
                    cleanupReplacementTemps(destination);
                } else {
                    copyFileAtomically(source, destination);
                }
            } else if (destination.exists() && !destination.delete()) {
                throw new IOException("Could not remove a stale appearance backup asset.");
            }
        }
    }

    private static boolean filesHaveSameContent(File source, File destination) throws IOException {
        if (!destination.isFile() || source.length() != destination.length()) return false;
        try (FileInputStream sourceInput = new FileInputStream(source);
             FileInputStream destinationInput = new FileInputStream(destination)) {
            byte[] sourceBuffer = new byte[32 * 1024];
            byte[] destinationBuffer = new byte[32 * 1024];
            while (true) {
                int sourceRead = sourceInput.read(sourceBuffer);
                if (sourceRead == -1) return destinationInput.read() == -1;
                if (sourceRead == 0) continue;

                int destinationOffset = 0;
                while (destinationOffset < sourceRead) {
                    int destinationRead = destinationInput.read(destinationBuffer,
                        destinationOffset, sourceRead - destinationOffset);
                    if (destinationRead == -1) return false;
                    destinationOffset += destinationRead;
                }
                for (int i = 0; i < sourceRead; i++) {
                    if (sourceBuffer[i] != destinationBuffer[i]) return false;
                }
            }
        }
    }

    /** Remove only this manager's abandoned atomic-replacement files after the backup is verified. */
    private static void cleanupReplacementTemps(File destination) throws IOException {
        File parent = destination.getParentFile();
        File temporary = new File(parent, "." + destination.getName() + ".tmp");
        File previous = new File(parent, "." + destination.getName() + ".previous");
        if (temporary.exists() && !temporary.delete())
            throw new IOException("Could not remove an abandoned appearance backup temporary file.");
        if (previous.exists() && !previous.delete())
            throw new IOException("Could not remove an obsolete appearance backup replacement.");
    }

    private static void copyAppearanceAssetsToHome(File backupDirectory) throws IOException {
        File filesRoot = new File(backupDirectory, "files");
        for (Map.Entry<String, File> entry : getAppearanceAssets().entrySet()) {
            File source = safeChild(filesRoot, entry.getKey());
            if (source.isFile()) copyFileAtomically(source, entry.getValue());
        }
    }

    private static File safeChild(File root, String relative) throws IOException {
        File canonicalRoot = root.getCanonicalFile();
        File candidate = new File(canonicalRoot, relative).getCanonicalFile();
        String rootPath = canonicalRoot.getPath();
        if (!candidate.getPath().startsWith(rootPath + File.separator))
            throw new IOException("Unsafe appearance backup path.");
        return candidate;
    }

    private static void writePropertiesAtomically(File destination, Properties profile) throws IOException {
        ensureDirectory(destination.getParentFile());
        File temporary = new File(destination.getParentFile(), "." + destination.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary, false)) {
            profile.store(output, "Termux appearance profile; do not edit by hand");
            output.getFD().sync();
        }
        replaceFile(temporary, destination);
    }

    private static void copyFileAtomically(File source, File destination) throws IOException {
        if (source.length() > MAX_PROFILE_FILE_BYTES)
            throw new IOException("An appearance asset is larger than the 64 MiB backup limit.");
        ensureDirectory(destination.getParentFile());
        File temporary = new File(destination.getParentFile(), "." + destination.getName() + ".tmp");
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(temporary, false)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            long total = 0;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_PROFILE_FILE_BYTES)
                    throw new IOException("An appearance asset exceeds the backup limit.");
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        }
        replaceFile(temporary, destination);
    }

    private static void replaceFile(File temporary, File destination) throws IOException {
        File previous = new File(destination.getParentFile(), "." + destination.getName() + ".previous");
        if (previous.exists() && !previous.delete())
            throw new IOException("Could not clear an old appearance backup replacement.");
        boolean hadOriginal = destination.exists();
        if (hadOriginal && !destination.renameTo(previous))
            throw new IOException("Could not preserve the existing appearance backup.");
        if (!temporary.renameTo(destination)) {
            if (hadOriginal) previous.renameTo(destination);
            throw new IOException("Could not commit the appearance backup file.");
        }
        if (previous.exists()) previous.delete();
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (directory == null) throw new IOException("The appearance backup directory is unavailable.");
        if (!directory.exists() && !directory.mkdirs())
            throw new IOException("Could not create the shared appearance backup folder.");
        if (!directory.isDirectory())
            throw new IOException("A file blocks the shared appearance backup folder.");
    }

    private static void deleteTree(File file) throws IOException {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteTree(child);
            }
        }
        if (!file.delete()) throw new IOException("Could not remove the appearance backup.");
    }
}
