package com.termux.app.storage;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;

import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Safe local shared-storage workspace support. HOME and PREFIX are never moved. */
public final class SdCardStorageManager {
    private static final String PREFS_NAME = "termux_sd_storage";
    private static final String PREF_WORKSPACE = "workspace_path";
    private static final String PREF_TREE_URI = "tree_uri";
    private static final String INIT_SCRIPT_NAME = ".termux-sd-workspace.sh";
    private static final String BEGIN_MARKER = "# BEGIN TERMUX SD WORKSPACE ENGINE";
    private static final String END_MARKER = "# END TERMUX SD WORKSPACE ENGINE";
    private static final String[] DIRECTORIES = {
        "Linux", "Projects", "OpenSource", "GitHub", "Downloads", "Builds",
        "Backups", "Archives", "ISO", "RootFS-Archives", "Documents", "Termux-Cache", "Termux-Command-Store"
    };

    private SdCardStorageManager() {}

    public static String getWorkspacePath(Context context) {
        return preferences(context).getString(PREF_WORKSPACE, null);
    }

    public static Uri getTreeUri(Context context) {
        String value = preferences(context).getString(PREF_TREE_URI, null);
        return value == null ? null : Uri.parse(value);
    }

    /** Restore every cold command bundle before removing the workspace hooks or SD permission. */
    private static void restoreCommandStorageBeforeDeactivate(Context context, File workspace) throws IOException {
        if (!verifyConfiguredWorkspace(context))
            throw new IOException("The SD workspace is unavailable. Reconnect the SD card before disabling it so cold commands can be restored.");
        File manager = new File(workspace, "Termux-Command-Store/command-storage.sh");
        if (!manager.isFile()) {
            File archiveDirectory = new File(workspace, "Termux-Command-Store/archives");
            File[] archives = archiveDirectory.listFiles((directory, name) -> name.endsWith(".tar"));
            if (archives != null && archives.length > 0)
                throw new IOException("Cold command archives exist but the restore manager is missing. The SD workspace was left active.");
            return;
        }

        File bash = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR, "bash");
        if (!bash.isFile() || !bash.canExecute())
            throw new IOException("The internal Termux Bash runtime is unavailable; the SD workspace was not disabled.");

        ProcessBuilder builder = new ProcessBuilder(
            bash.getAbsolutePath(), manager.getAbsolutePath(), "restore-all");
        java.util.Map<String, String> environment = builder.environment();
        environment.put("PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        environment.put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
        environment.put("WORKSPACE", workspace.getCanonicalPath());
        environment.put("TERMUX_SD_WORKSPACE", workspace.getCanonicalPath());
        environment.put("TERMUX_COMMAND_STORAGE_ROOT",
            new File(workspace, "Termux-Command-Store").getCanonicalPath());
        environment.put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + ":" +
            TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/applets");
        builder.redirectErrorStream(true);

        Process process = builder.start();
        StringBuilder outputText = new StringBuilder();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
            new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (outputText.length() < 4096) outputText.append(line).append('\n');
            }
        }
        final int exitCode;
        try {
            exitCode = process.waitFor();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroy();
            throw new IOException("Command storage restoration was interrupted; the SD workspace remains active.", interrupted);
        }
        if (exitCode != 0)
            throw new IOException("Could not restore every cold command bundle. The SD workspace remains active. " +
                outputText.toString().trim());
    }

    /** Select, map, test and activate a removable SD-card directory. */
    public static File activate(Context context, Uri treeUri, int grantFlags) throws IOException {
        if (treeUri == null) throw new IOException("No SD-card folder was selected.");
        int flags = requireReadWriteGrantFlags(grantFlags);
        File workspace = resolveWorkspaceTreeToFile(context, treeUri);
        String canonicalWorkspace = workspace.getCanonicalPath();
        String existingWorkspace = getWorkspacePath(context);
        if (existingWorkspace != null) {
            if (new File(existingWorkspace).getCanonicalPath().equals(canonicalWorkspace) &&
                treeUri.equals(getTreeUri(context)) && verifyConfiguredWorkspace(context))
                return workspace;
            throw new IOException("An SD-card workspace is already configured. Disable it before selecting a different folder.");
        }
        ensureWritableDirectory(workspace);
        createWorkspaceDirectories(workspace);
        verifyWriteAccess(workspace);

        try {
            context.getContentResolver().takePersistableUriPermission(treeUri, flags);
        } catch (SecurityException | UnsupportedOperationException e) {
            throw new IOException("Android did not allow persistent access to the selected folder.", e);
        }

        try {
            installCommandStorageScript(context, workspace);
            writeShellInitScript(workspace);
            installShellStartupIntegration(workspace);
        } catch (IOException e) {
            try {
                removeShellStartupIntegration();
            } catch (IOException ignored) {
                // Preserve the original error; startup markers are guarded against malformed edits.
            }
            File initScript = new File(workspace, INIT_SCRIPT_NAME);
            if (initScript.exists()) initScript.delete();
            try {
                context.getContentResolver().releasePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) {
                // Permission may already have been revoked.
            }
            throw e;
        }
        preferences(context).edit()
            .putString(PREF_WORKSPACE, workspace.getCanonicalPath())
            .putString(PREF_TREE_URI, treeUri.toString())
            .apply();
        WeeklyDriveBackupScheduler.scheduleIfReady(context);
        AdaptiveStorageEngine.schedule(context);
        return workspace;
    }

    static int requireReadWriteGrantFlags(int grantFlags) throws IOException {
        int required = Intent.FLAG_GRANT_READ_URI_PERMISSION |
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        int granted = grantFlags & required;
        if (granted != required)
            throw new IOException("Android must grant both read and write access to the selected SD-card folder.");
        return granted;
    }

    public static boolean verifyConfiguredWorkspace(Context context) {
        String path = getWorkspacePath(context);
        if (path == null) return false;
        try {
            File workspace = new File(path);
            if (!workspace.isDirectory()) return false;
            verifyWriteAccess(workspace);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Remove only the startup hook and saved permission. SD-card data is retained. */
    public static void deactivate(Context context) throws IOException {
        String path = getWorkspacePath(context);
        if (path != null) {
            File workspace = new File(path).getCanonicalFile();
            restoreCommandStorageBeforeDeactivate(context, workspace);
            removeShellStartupIntegration();
            File script = new File(workspace, INIT_SCRIPT_NAME);
            if (script.exists()) {
                String content = readText(script);
                if (!content.startsWith("# Generated by Termux SD Card Storage Engine."))
                    throw new IOException("The reserved SD workspace startup-script file was modified; it was left untouched.");
                if (!script.delete())
                    throw new IOException("Could not remove the SD workspace startup script.");
            }
        }

        Uri treeUri = getTreeUri(context);
        if (treeUri != null) {
            try {
                context.getContentResolver().releasePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) {
                // Permission may already have been revoked.
            }
        }
        preferences(context).edit().clear().apply();
        AdaptiveStorageEngine.cancel(context);
        WeeklyDriveBackupScheduler.scheduleIfReady(context);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static File resolveWorkspaceTreeToFile(Context context, Uri treeUri) throws IOException {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
            throw new IOException("Direct shared-storage mapping requires Android 11 or newer.");

        final String documentId;
        try {
            documentId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (RuntimeException e) {
            throw new IOException("Android returned an invalid folder reference.", e);
        }

        int separator = documentId.indexOf(':');
        if (separator <= 0)
            throw new IOException("Choose a local phone-storage or removable SD-card folder. Cloud providers cannot be mounted as shell paths.");

        String volumeId = documentId.substring(0, separator);
        String relativePath = normalizeRelativePath(documentId.substring(separator + 1));
        StorageManager storageManager =
            (StorageManager) context.getSystemService(Context.STORAGE_SERVICE);
        if (storageManager == null) throw new IOException("Android storage manager is unavailable.");

        File volumeRoot = null;
        if ("primary".equalsIgnoreCase(volumeId)) {
            volumeRoot = Environment.getExternalStorageDirectory();
        } else {
            for (StorageVolume volume : storageManager.getStorageVolumes()) {
                String uuid = volume.getUuid();
                if (volume.isRemovable() && uuid != null && uuid.equalsIgnoreCase(volumeId)) {
                    volumeRoot = volume.getDirectory();
                    break;
                }
            }
        }

        if (volumeRoot == null || !volumeRoot.isDirectory())
            throw new IOException("The selected phone or SD-card storage volume is not mounted.");

        File canonicalRoot = volumeRoot.getCanonicalFile();
        File selected = relativePath.length() == 0 ? canonicalRoot :
            new File(canonicalRoot, relativePath).getCanonicalFile();
        String rootPath = canonicalRoot.getPath();
        String selectedPath = selected.getPath();
        if (!selectedPath.equals(rootPath) &&
            !selectedPath.startsWith(rootPath + File.separator))
            throw new IOException("The selected folder resolves outside its storage volume.");
        return selected;
    }

    static String normalizeRelativePath(String path) throws IOException {
        if (path == null || path.length() == 0) return "";
        if (path.startsWith("/") || path.indexOf('\\') >= 0)
            throw new IOException("Invalid SD-card folder path.");

        String[] parts = path.split("/");
        StringBuilder normalized = new StringBuilder();
        for (String part : parts) {
            if (part.length() == 0) continue;
            if (".".equals(part) || "..".equals(part))
                throw new IOException("The selected folder contains an unsafe path component.");
            if (normalized.length() > 0) normalized.append(File.separator);
            normalized.append(part);
        }
        return normalized.toString();
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static void ensureWritableDirectory(File directory) throws IOException {
        if (!directory.exists() && !directory.mkdirs())
            throw new IOException("Could not create the selected SD-card directory.");
        if (!directory.isDirectory() || !directory.canRead() || !directory.canWrite())
            throw new IOException("Termux cannot read and write the selected SD-card directory.");
    }

    private static void createWorkspaceDirectories(File workspace) throws IOException {
        for (String name : DIRECTORIES) {
            File directory = new File(workspace, name);
            if (!directory.exists() && !directory.mkdirs())
                throw new IOException("Could not create SD-card folder: " + name);
            if (!directory.isDirectory())
                throw new IOException("A non-directory item already exists at: " + name);
        }
    }

    private static void verifyWriteAccess(File workspace) throws IOException {
        File testFile = new File(workspace, ".termux-sd-write-test-" + System.nanoTime());
        byte[] expected = "termux-sd-storage-ok".getBytes(StandardCharsets.UTF_8);
        try {
            try (FileOutputStream output = new FileOutputStream(testFile)) {
                output.write(expected);
                output.getFD().sync();
            }
            byte[] actual = new byte[expected.length];
            try (FileInputStream input = new FileInputStream(testFile)) {
                int offset = 0;
                while (offset < actual.length) {
                    int count = input.read(actual, offset, actual.length - offset);
                    if (count < 0) break;
                    offset += count;
                }
                if (offset != expected.length)
                    throw new IOException("SD-card read-back test returned incomplete data.");
            }
            for (int i = 0; i < expected.length; i++) {
                if (actual[i] != expected[i])
                    throw new IOException("SD-card read-back verification failed.");
            }
        } finally {
            if (testFile.exists() && !testFile.delete()) testFile.deleteOnExit();
        }
    }

    /** Refresh only the generated workspace hook to retire old cache redirections. */
    public static void refreshConfiguredWorkspaceScript(Context context) {
        String path = getWorkspacePath(context);
        if (path == null || !verifyConfiguredWorkspace(context)) return;
        try {
            File workspace = new File(path).getCanonicalFile();
            File script = new File(workspace, INIT_SCRIPT_NAME);
            if (!script.isFile()) return;
            String existing = readText(script);
            if (!existing.startsWith("# Generated by Termux SD Card Storage Engine.")) return;
            installCommandStorageScript(context, workspace);
            writeShellInitScript(workspace);
        } catch (IOException ignored) {
            // Leave the last valid generated script untouched if storage is unavailable.
        }
    }

    /** Install the shell-side command storage manager into the configured SD workspace. */
    private static void installCommandStorageScript(Context context, File workspace) throws IOException {
        File store = new File(workspace, "Termux-Command-Store");
        ensureWritableDirectory(store);
        File manager = new File(store, "command-storage.sh");
        if (manager.exists()) {
            String existing = readText(manager);
            if (!existing.startsWith("# Generated by Termux Command-Aware Storage Manager.")) {
                throw new IOException("The reserved command-storage manager file already exists and was left untouched.");
            }
        }

        StringBuilder value = new StringBuilder();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
            new java.io.InputStreamReader(context.getAssets().open("termux-command-storage.sh"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                value.append(line).append('\n');
                if (value.length() > 256 * 1024)
                    throw new IOException("The packaged command-storage manager is unexpectedly large.");
            }
        }
        if (!value.toString().startsWith("# Generated by Termux Command-Aware Storage Manager.")) {
            throw new IOException("The packaged command-storage manager has an invalid identity marker.");
        }
        writeTextAtomically(manager, value.toString());
        manager.setReadable(true, false);
    }

    private static void writeShellInitScript(File workspace) throws IOException {
        StringBuilder script = new StringBuilder();
        script.append("# Generated by Termux SD Card Storage Engine. Do not edit manually.\n");
        addExport(script, "TERMUX_SD_WORKSPACE", workspace.getCanonicalPath());
        addExport(script, "WORKSPACE", workspace.getCanonicalPath());
        addExport(script, "PROJECTS", new File(workspace, "Projects").getPath());
        addExport(script, "LINUX_FILES", new File(workspace, "Linux").getPath());
        addExport(script, "OPENSOURCE", new File(workspace, "OpenSource").getPath());
        addExport(script, "GITHUB", new File(workspace, "GitHub").getPath());
        addExport(script, "DOWNLOADS", new File(workspace, "Downloads").getPath());
        addExport(script, "BUILDS", new File(workspace, "Builds").getPath());
        addExport(script, "BACKUPS", new File(workspace, "Backups").getPath());
        addExport(script, "ISO", new File(workspace, "ISO").getPath());
        addExport(script, "ROOTFS_ARCHIVES", new File(workspace, "RootFS-Archives").getPath());
        // Redirect only after a complete cache tree has been safely moved off HOME.
        File cacheRoot = new File(workspace, "Termux-Cache");
        ensureWritableDirectory(cacheRoot);
        File npmCacheRoot = new File(cacheRoot, "npm");
        File npmCacheData = new File(npmCacheRoot, "_cacache");
        File bunCacheDirectory = new File(cacheRoot, "bun/install-cache");
        File home = TermuxConstants.TERMUX_HOME_DIR;
        String npmSource = new File(home, ".npm/_cacache").getCanonicalPath();
        String bunSource = new File(home, ".bun/install/cache").getCanonicalPath();
        String npmMarker = new File(cacheRoot, ".npm-cache-active").getCanonicalPath();
        String bunMarker = new File(cacheRoot, ".bun-cache-active").getCanonicalPath();
        String legacyXdgCache = new File(cacheRoot, "xdg").getCanonicalPath();
        String npmCache = npmCacheRoot.getCanonicalPath();
        String npmCacheDataPath = npmCacheData.getCanonicalPath();
        String bunCache = bunCacheDirectory.getCanonicalPath();

        // Retire the old app-managed XDG redirect without touching any user-selected XDG path.
        script.append("case \"$XDG_CACHE_HOME\" in ")
            .append(shellQuote(legacyXdgCache)).append("|")
            .append(shellQuote(legacyXdgCache + File.separator)).append("*) unset XDG_CACHE_HOME ;; esac\n");

        script.append("__termux_adaptive_apply_cache_paths() {\n");
        script.append("  if [ -d ").append(shellQuote(npmCacheDataPath))
            .append(" ] && [ -w ").append(shellQuote(npmCacheDataPath))
            .append(" ] && { [ -f ").append(shellQuote(npmMarker))
            .append(" ] || [ ! -d ").append(shellQuote(npmSource)).append(" ]; }; then\n");
        script.append("    if { [ -z \"${npm_config_cache-}\" ] || [ \"${npm_config_cache-}\" = ")
            .append(shellQuote(npmCache)).append(" ]; } && { [ -z \"${NPM_CONFIG_CACHE-}\" ] || [ \"${NPM_CONFIG_CACHE-}\" = ")
            .append(shellQuote(npmCache)).append(" ]; }; then\n");
        script.append("      export npm_config_cache=").append(shellQuote(npmCache)).append("\n");
        script.append("      export NPM_CONFIG_CACHE=\"$npm_config_cache\"\n");
        script.append("    fi\n");
        script.append("  else\n");
        script.append("    if [ \"${npm_config_cache-}\" = ").append(shellQuote(npmCache))
            .append(" ]; then unset npm_config_cache; fi\n");
        script.append("    if [ \"${NPM_CONFIG_CACHE-}\" = ").append(shellQuote(npmCache))
            .append(" ]; then unset NPM_CONFIG_CACHE; fi\n");
        script.append("  fi\n");

        script.append("  if [ -d ").append(shellQuote(bunCache))
            .append(" ] && [ -w ").append(shellQuote(bunCache))
            .append(" ] && { [ -f ").append(shellQuote(bunMarker))
            .append(" ] || [ ! -d ").append(shellQuote(bunSource)).append(" ]; }; then\n");
        script.append("    if [ -z \"${BUN_INSTALL_CACHE_DIR-}\" ] || [ \"${BUN_INSTALL_CACHE_DIR-}\" = ")
            .append(shellQuote(bunCache)).append(" ]; then\n");
        script.append("      export BUN_INSTALL_CACHE_DIR=").append(shellQuote(bunCache)).append("\n");
        script.append("    fi\n");
        script.append("  else\n");
        script.append("    if [ \"${BUN_INSTALL_CACHE_DIR-}\" = ").append(shellQuote(bunCache))
            .append(" ]; then unset BUN_INSTALL_CACHE_DIR; fi\n");
        script.append("  fi\n");
        script.append("}\n");
        script.append("__termux_adaptive_apply_cache_paths\n");

        // Command-aware cold storage: restore a cold command on command-not-found, then
        // archive eligible entry points after the command has completed at the next prompt.
        File commandStorageScriptFile = new File(workspace, "Termux-Command-Store/command-storage.sh");
        String commandStorageScript = shellQuote(commandStorageScriptFile.getCanonicalPath());
        String internalBash = shellQuote(new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR, "bash").getCanonicalPath());
        script.append("TERMUX_COMMAND_STORAGE_ROOT=").append(shellQuote(new File(workspace, "Termux-Command-Store").getCanonicalPath())).append("\n");
        script.append("export TERMUX_COMMAND_STORAGE_ROOT\n");
        script.append("__termux_command_storage_run_script_interpreter() {\n");
        script.append("  local __termux_interpreter=\"$1\"; shift\n");
        script.append("  case \"$__termux_interpreter:${1-}\" in python:-c|python:-m|python2:-c|python2:-m|python3:-c|python3:-m|node:-e|node:-p|node:--eval|node:--print|deno:-e|deno:--eval|bash:-c|sh:-c|ruby:-e|perl:-e|php:-r) command \"$__termux_interpreter\" \"$@\"; return $? ;; esac\n");
        script.append("  local __termux_script_arg\n");
        script.append("  for __termux_script_arg in \"$@\"; do\n");
        script.append("    case \"$__termux_script_arg\" in -*) continue ;; esac\n");
        script.append("    [ -n \"$__termux_script_arg\" ] || continue\n");
        script.append("    ").append(internalBash).append(" ").append(commandStorageScript).append(" prepare-script \"$__termux_script_arg\" >/dev/null 2>&1 || return 1\n");
        script.append("    break\n");
        script.append("  done\n");
        script.append("  command \"$__termux_interpreter\" \"$@\"\n");
        script.append("}\n");
        script.append("if [ -r ").append(commandStorageScript).append(" ] && [ -x ").append(internalBash).append(" ]; then\n");
        script.append("  if [ -n \"$ZSH_VERSION\" ]; then\n");
        script.append("    if (( $+functions[command_not_found_handler] )); then\n");
        script.append("      functions -c command_not_found_handler __termux_saved_command_not_found_handler\n");
        script.append("    fi\n");
        script.append("    command_not_found_handler() {\n");
        script.append("      local __termux_missing_command=\"\${1##*/}\"\n");
        script.append("      if [ -n \"$__termux_missing_command\" ] && ").append(internalBash).append(" ").append(commandStorageScript).append(" restore \"$__termux_missing_command\"; then\n");
        script.append("        rehash\n");
        script.append("        command \"$@\"\n");
        script.append("        return $?\n");
        script.append("      fi\n");
        script.append("      if (( $+functions[__termux_saved_command_not_found_handler] )); then\n");
        script.append("        __termux_saved_command_not_found_handler \"$@\"\n");
        script.append("        return $?\n");
        script.append("      fi\n");
        script.append("      print -u2 -- \"zsh: command not found: $__termux_missing_command\"\n");
        script.append("      return 127\n");
        script.append("    }\n");
        script.append("    __termux_command_storage_run_package_manager() {\n");
        script.append("      local __termux_pm_command=\"$1\"; shift\n");
        script.append("      ").append(internalBash).append(" ").append(commandStorageScript).append(" restore-all >/dev/null 2>&1 || return 1\n");
        script.append("      local __termux_pm_status=0\n");
        script.append("      command \"$__termux_pm_command\" \"$@\" || __termux_pm_status=$?\n");
        script.append("      ").append(internalBash).append(" ").append(commandStorageScript).append(" sweep-refresh >/dev/null 2>&1 || true\n");
        script.append("      return \"$__termux_pm_status\"\n");
        script.append("    }\n");
        script.append("    if ! alias apt-get >/dev/null 2>&1; then alias apt-get='__termux_command_storage_run_package_manager apt-get'; fi\n");
        script.append("    for __termux_pm_command in apt dpkg pkg npm pnpm yarn bun pip pip3 pipx uv poetry cargo go gem; do\n");
        script.append("      if (( ! $+functions[$__termux_pm_command] && ! $+aliases[$__termux_pm_command] )); then\n");
        script.append("        eval \"$__termux_pm_command() { __termux_command_storage_run_package_manager \\\"$__termux_pm_command\\\" \\\"\\$@\\\"; }\"\n");
        script.append("      fi\n");
        script.append("    done\n");
        script.append("    for __termux_interpreter in python python2 python3 bash sh node ruby perl php lua Rscript julia deno; do\n");
        script.append("      if (( ! $+functions[$__termux_interpreter] && ! $+aliases[$__termux_interpreter] )); then\n");
        script.append("        eval \"$__termux_interpreter() { __termux_command_storage_run_script_interpreter \\\"$__termux_interpreter\\\" \\\"\\$@\\\"; }\"\n");
        script.append("      fi\n");
        script.append("    done\n");
        script.append("    __termux_command_storage_prompt() { local __termux_previous_status=$?; if ").append(internalBash).append(" ").append(commandStorageScript).append(" sweep >/dev/null 2>&1; then rehash; fi; return $__termux_previous_status; }\n");
        script.append("    autoload -Uz add-zsh-hook 2>/dev/null || true\n");
        script.append("    add-zsh-hook precmd __termux_command_storage_prompt 2>/dev/null || true\n");
        script.append("  elif [ -n \"$BASH_VERSION\" ]; then\n");
        script.append("    if declare -F command_not_found_handle >/dev/null 2>&1; then\n");
        script.append("      eval \"$(declare -f command_not_found_handle | sed '1s/command_not_found_handle/__termux_saved_command_not_found_handle/')\"\n");
        script.append("    fi\n");
        script.append("    command_not_found_handle() {\n");
        script.append("      local __termux_missing_command=\"\${1##*/}\"\n");
        script.append("      if [ -n \"$__termux_missing_command\" ] && ").append(internalBash).append(" ").append(commandStorageScript).append(" restore \"$__termux_missing_command\"; then\n");
        script.append("        hash -r\n");
        script.append("        command \"$@\"\n");
        script.append("        return $?\n");
        script.append("      fi\n");
        script.append("      if declare -F __termux_saved_command_not_found_handle >/dev/null 2>&1; then\n");
        script.append("        __termux_saved_command_not_found_handle \"$@\"\n");
        script.append("        return $?\n");
        script.append("      fi\n");
        script.append("      printf 'bash: %s: command not found\\\\n' \"$__termux_missing_command\" >&2\n");
        script.append("      return 127\n");
        script.append("    }\n");
        script.append("    __termux_command_storage_run_package_manager() {\n");
        script.append("      local __termux_pm_command=\"$1\"; shift\n");
        script.append("      ").append(internalBash).append(" ").append(commandStorageScript).append(" restore-all >/dev/null 2>&1 || return 1\n");
        script.append("      local __termux_pm_status=0\n");
        script.append("      command \"$__termux_pm_command\" \"$@\" || __termux_pm_status=$?\n");
        script.append("      ").append(internalBash).append(" ").append(commandStorageScript).append(" sweep-refresh >/dev/null 2>&1 || true\n");
        script.append("      return \"$__termux_pm_status\"\n");
        script.append("    }\n");
        script.append("    if ! alias apt-get >/dev/null 2>&1; then alias apt-get='__termux_command_storage_run_package_manager apt-get'; fi\n");
        script.append("    for __termux_pm_command in apt dpkg pkg npm pnpm yarn bun pip pip3 pipx uv poetry cargo go gem; do\n");
        script.append("      if ! declare -F \"$__termux_pm_command\" >/dev/null 2>&1 && ! alias \"$__termux_pm_command\" >/dev/null 2>&1; then\n");
        script.append("        eval \"$__termux_pm_command() { __termux_command_storage_run_package_manager \\\"$__termux_pm_command\\\" \\\"\\$@\\\"; }\"\n");
        script.append("      fi\n");
        script.append("    done\n");
        script.append("    for __termux_interpreter in python python2 python3 bash sh node ruby perl php lua Rscript julia deno; do\n");
        script.append("      if ! declare -F \"$__termux_interpreter\" >/dev/null 2>&1 && ! alias \"$__termux_interpreter\" >/dev/null 2>&1; then\n");
        script.append("        eval \"$__termux_interpreter() { __termux_command_storage_run_script_interpreter \\\"$__termux_interpreter\\\" \\\"\\$@\\\"; }\"\n");
        script.append("      fi\n");
        script.append("    done\n");
        script.append("    __termux_command_storage_prompt() { local __termux_previous_status=$?; if ").append(internalBash).append(" ").append(commandStorageScript).append(" sweep >/dev/null 2>&1; then hash -r; fi; return $__termux_previous_status; }\n");
        script.append("    if declare -p PROMPT_COMMAND 2>/dev/null | grep -q 'declare -a'; then\n");
        script.append("      case \"$(declare -p PROMPT_COMMAND 2>/dev/null)\" in *'__termux_command_storage_prompt'*) ;; *) PROMPT_COMMAND+=(__termux_command_storage_prompt) ;; esac\n");
        script.append("    elif declare -p PROMPT_COMMAND >/dev/null 2>&1; then\n");
        script.append("      case \";$PROMPT_COMMAND;\" in *';__termux_command_storage_prompt;'*) ;; *) if [ -n \"$PROMPT_COMMAND\" ]; then PROMPT_COMMAND=\"$PROMPT_COMMAND;__termux_command_storage_prompt\"; else PROMPT_COMMAND=__termux_command_storage_prompt; fi ;; esac\n");
        script.append("    else\n");
        script.append("      PROMPT_COMMAND=__termux_command_storage_prompt\n");
        script.append("    fi\n");
        script.append("  fi\n");
        script.append("fi\n");


        // Install the local command hook once even when multiple startup files source this script.
        script.append("if [ \"${__TERMUX_ADAPTIVE_STORAGE_HOOK_INITIALIZED:-0}\" != 1 ]; then\n");
        script.append("  __TERMUX_ADAPTIVE_STORAGE_HOOK_INITIALIZED=1\n");
        script.append("  __TERMUX_ADAPTIVE_STORAGE_PROMPT_READY=0\n");
        script.append("  __termux_adaptive_storage_prompt() {\n");
        script.append("    local __termux_adaptive_previous_status=$?\n");
        script.append("    __termux_adaptive_apply_cache_paths\n");
        script.append("    if [ \"$__TERMUX_ADAPTIVE_STORAGE_PROMPT_READY\" = 1 ] && [ -x /system/bin/am ]; then\n");
        script.append("      ( /system/bin/am broadcast -a ")
            .append(shellQuote(AdaptiveStorageEngine.ACTION_TRIGGER))
            .append(" -p 'com.termux' >/dev/null 2>&1 ) </dev/null >/dev/null 2>&1 &\n");
        script.append("    fi\n");
        script.append("    __TERMUX_ADAPTIVE_STORAGE_PROMPT_READY=1\n");
        script.append("    return \"$__termux_adaptive_previous_status\"\n");
        script.append("  }\n");
        script.append("  if [ -n \"$ZSH_VERSION\" ]; then\n");
        script.append("    autoload -Uz add-zsh-hook 2>/dev/null || true\n");
        script.append("    add-zsh-hook precmd __termux_adaptive_storage_prompt 2>/dev/null || true\n");
        script.append("  elif [ -n \"$BASH_VERSION\" ]; then\n");
        script.append("    if declare -p PROMPT_COMMAND 2>/dev/null | grep -q 'declare -a'; then\n");
        script.append("      case \"$(declare -p PROMPT_COMMAND 2>/dev/null)\" in *'__termux_adaptive_storage_prompt'*) ;; *) PROMPT_COMMAND+=(__termux_adaptive_storage_prompt) ;; esac\n");
        script.append("    elif declare -p PROMPT_COMMAND >/dev/null 2>&1; then\n");
        script.append("      case \";$PROMPT_COMMAND;\" in *';__termux_adaptive_storage_prompt;'*) ;; *) if [ -n \"$PROMPT_COMMAND\" ]; then PROMPT_COMMAND=\"$PROMPT_COMMAND;__termux_adaptive_storage_prompt\"; else PROMPT_COMMAND=__termux_adaptive_storage_prompt; fi ;; esac\n");
        script.append("    else\n");
        script.append("      PROMPT_COMMAND=__termux_adaptive_storage_prompt\n");
        script.append("    fi\n");
        script.append("  fi\n");
        script.append("fi\n");
        appendCdFunction(script, "cproj", "PROJECTS");
        appendCdFunction(script, "clinux", "LINUX_FILES");
        appendCdFunction(script, "csource", "OPENSOURCE");
        appendCdFunction(script, "cgithub", "GITHUB");
        appendCdFunction(script, "cdownloads", "DOWNLOADS");
        appendCdFunction(script, "cbuilds", "BUILDS");
        appendCdFunction(script, "ciso", "ISO");
        appendCdFunction(script, "crootfs", "ROOTFS_ARCHIVES");
        script.append("cd ").append((char) 34).append("$WORKSPACE").append((char) 34)
            .append(" 2>/dev/null || true").append('\n');

        File initScript = new File(workspace, INIT_SCRIPT_NAME);
        if (initScript.exists()) {
            String existing = readText(initScript);
            if (!existing.startsWith("# Generated by Termux SD Card Storage Engine."))
                throw new IOException("A file already exists at the reserved SD workspace startup-script name.");
        }
        try (FileOutputStream output = new FileOutputStream(initScript, false)) {
            output.write(script.toString().getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
    }

    private static void addExport(StringBuilder script, String name, String value) {
        script.append("export ").append(name).append("=").append(shellQuote(value)).append('\n');
    }

    private static void appendCdFunction(StringBuilder script, String functionName, String variable) {
        script.append(functionName).append("() { cd ").append((char) 34)
            .append("$").append(variable).append((char) 34).append("; }").append('\n');
    }

    private static void installShellStartupIntegration(File workspace) throws IOException {
        String scriptPath = shellQuote(new File(workspace, INIT_SCRIPT_NAME).getCanonicalPath());
        String block = "\n" + BEGIN_MARKER + "\n[ -r " + scriptPath + " ] && . " + scriptPath +
            "\n" + END_MARKER + "\n";
        String[] startupFiles = {".bashrc", ".bash_profile", ".profile", ".zshrc", ".zprofile"};
        File home = TermuxConstants.TERMUX_HOME_DIR;
        if (!home.exists() && !home.mkdirs())
            throw new IOException("Could not access the internal Termux home directory.");

        // Prepare every update before replacing files, so a preflight failure cannot leave
        // only part of the startup configuration changed.
        String[] updatedContents = new String[startupFiles.length];
        for (int i = 0; i < startupFiles.length; i++) {
            File file = new File(home, startupFiles[i]);
            String current = file.isFile() ? readText(file) : "";
            String cleaned = removeMarkedBlocks(current);
            if (current.contains(BEGIN_MARKER) && cleaned.equals(current))
                throw new IOException("An incomplete SD workspace marker exists in " + startupFiles[i] + ".");
            StringBuilder updated = new StringBuilder(cleaned);
            if (updated.length() > 0 && updated.charAt(updated.length() - 1) != '\n')
                updated.append('\n');
            updated.append(block);
            updatedContents[i] = updated.toString();
        }

        for (int i = 0; i < startupFiles.length; i++)
            writeTextAtomically(new File(home, startupFiles[i]), updatedContents[i]);
    }

    private static void writeTextAtomically(File destination, String content) throws IOException {
        File parent = destination.getParentFile();
        File temporary = new File(parent, destination.getName() + ".sd-workspace.tmp");
        try (FileOutputStream output = new FileOutputStream(temporary, false)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        if (!temporary.renameTo(destination)) {
            if (temporary.exists()) temporary.delete();
            throw new IOException("Could not safely update shell startup file: " + destination.getName());
        }
    }

    private static void removeShellStartupIntegration() throws IOException {
        String[] startupFiles = {".bashrc", ".bash_profile", ".profile", ".zshrc", ".zprofile"};
        File home = TermuxConstants.TERMUX_HOME_DIR;
        for (String name : startupFiles) {
            File file = new File(home, name);
            if (!file.isFile()) continue;
            String text = readText(file);
            String cleaned = removeMarkedBlocks(text);
            if (text.contains(BEGIN_MARKER) && cleaned.equals(text))
                throw new IOException("Cannot safely remove a damaged SD workspace marker from " + name + ".");
            if (!cleaned.equals(text))
                writeTextAtomically(file, cleaned);
        }
    }

    private static String removeMarkedBlocks(String value) {
        if (!value.contains(BEGIN_MARKER) && !value.contains(END_MARKER))
            return value;
        String[] lines = value.split("\n", -1);
        StringBuilder result = new StringBuilder();
        boolean removing = false;
        for (String line : lines) {
            if (BEGIN_MARKER.equals(line)) {
                if (removing) return value;
                removing = true;
                continue;
            }
            if (END_MARKER.equals(line)) {
                if (!removing) return value;
                removing = false;
                continue;
            }
            if (!removing) result.append(line).append("\n");
        }
        // Leave the user's original file untouched if the markers are unbalanced.
        if (removing) return value;
        return result.toString();
    }

    private static String readText(File file) throws IOException {
        if (file.length() > 1024 * 1024)
            throw new IOException("Refusing to edit an unusually large startup file: " + file.getName());
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            if (offset != bytes.length)
                throw new IOException("Could not read startup file: " + file.getName());
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
