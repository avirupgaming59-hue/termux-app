package com.termux.app.activities;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.AtomicFile;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.shell.command.ExecutionCommand.Runner;
import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inspect public GitHub repositories, save their URLs locally, or install supported
 * project types directly into Termux. It never copies a repository through an external
 * staging folder: git clones directly into the selected project workspace.
 */
public final class RepositoryInstallerActivity extends AppCompatActivity {

    private static final int MAX_API_RESPONSE_BYTES = 6 * 1024 * 1024;
    private static final int MAX_SOURCE_FILE_BYTES = 512 * 1024;
    private static final Pattern GITHUB_URL = Pattern.compile(
        "^(?:https://)?(?:www\\.)?github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_SCRIPT_NAME = Pattern.compile("^[A-Za-z0-9:_-]{1,64}$");
    private static final Pattern SAFE_PROJECT_FILE = Pattern.compile("^[A-Za-z0-9_./-]{1,180}$");
    private static final Pattern PORT_PATTERN = Pattern.compile(
        "(?i)(?:localhost|127\\.0\\.0\\.1):([0-9]{2,5})|(?:--port|PORT=)\\s*[:=]?\\s*([0-9]{2,5})");

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private EditText repositoryInput;
    private TextView statusText;
    private LinearLayout savedList;
    private Button installButton;
    private Button saveButton;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setTitle(R.string.repo_installer_title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content);

        TextView intro = new TextView(this);
        intro.setText(R.string.repo_installer_notice);
        intro.setTextSize(14);
        content.addView(intro, params());

        repositoryInput = new EditText(this);
        repositoryInput.setSingleLine(true);
        repositoryInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
            android.text.InputType.TYPE_TEXT_VARIATION_URI);
        repositoryInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        repositoryInput.setHint(R.string.repo_installer_url_hint);
        LinearLayout.LayoutParams inputParams = params();
        inputParams.topMargin = dp(18);
        content.addView(repositoryInput, inputParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = params();
        actionsParams.topMargin = dp(12);
        content.addView(actions, actionsParams);

        installButton = new Button(this);
        installButton.setText(R.string.repo_installer_install_now);
        actions.addView(installButton, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        saveButton = new Button(this);
        saveButton.setText(R.string.repo_installer_save_now);
        actions.addView(saveButton, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusText = new TextView(this);
        statusText.setTextSize(13);
        statusText.setPadding(0, dp(16), 0, dp(12));
        content.addView(statusText, params());

        TextView savedTitle = new TextView(this);
        savedTitle.setText(R.string.repo_installer_saved_title);
        savedTitle.setTextSize(16);
        savedTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams savedTitleParams = params();
        savedTitleParams.topMargin = dp(14);
        content.addView(savedTitle, savedTitleParams);

        savedList = new LinearLayout(this);
        savedList.setOrientation(LinearLayout.VERTICAL);
        content.addView(savedList, params());

        installButton.setOnClickListener(view -> inspectAndInstall());
        saveButton.setOnClickListener(view -> inspectAndSave());

        setContentView(scroll);
        refreshSavedList();
    }

    private void inspectAndInstall() {
        final RepoCoordinates coordinates;
        try {
            coordinates = parseRepositoryUrl(repositoryInput.getText().toString());
        } catch (IOException error) {
            showMessage(getString(R.string.repo_installer_invalid_url, error.getMessage()));
            return;
        }
        setBusy(true, R.string.repo_installer_inspecting);
        executor.execute(() -> {
            try {
                RepositoryInspection inspection = inspectRepository(coordinates);
                mainHandler.post(() -> {
                    setBusy(false, 0);
                    showInstallationReview(inspection);
                });
            } catch (Exception error) {
                mainHandler.post(() -> {
                    setBusy(false, 0);
                    showMessage(getString(R.string.repo_installer_inspection_failed,
                        safeMessage(error)));
                });
            }
        });
    }

    private void inspectAndSave() {
        final RepoCoordinates coordinates;
        try {
            coordinates = parseRepositoryUrl(repositoryInput.getText().toString());
        } catch (IOException error) {
            showMessage(getString(R.string.repo_installer_invalid_url, error.getMessage()));
            return;
        }
        setBusy(true, R.string.repo_installer_inspecting);
        executor.execute(() -> {
            try {
                RepositoryInspection inspection = inspectRepository(coordinates);
                if (inspection.ageRestrictedService)
                    throw new IOException(getString(R.string.repo_installer_restricted_service));
                saveRepositoryUrl(inspection.canonicalUrl);
                mainHandler.post(() -> {
                    setBusy(false, 0);
                    statusText.setText(getString(R.string.repo_installer_saved_message,
                        inspection.fullName));
                    refreshSavedList();
                });
            } catch (Exception error) {
                mainHandler.post(() -> {
                    setBusy(false, 0);
                    showMessage(getString(R.string.repo_installer_inspection_failed,
                        safeMessage(error)));
                });
            }
        });
    }

    private void showInstallationReview(RepositoryInspection inspection) {
        if (inspection.ageRestrictedService) {
            showMessage(getString(R.string.repo_installer_restricted_service));
            return;
        }

        StringBuilder message = new StringBuilder();
        message.append(getString(R.string.repo_installer_review_repo, inspection.fullName));
        if (!inspection.description.isEmpty())
            message.append("\n\n").append(inspection.description);
        message.append("\n").append(getString(R.string.repo_installer_review_license,
            inspection.licenseName));
        message.append("\n\n").append(getString(R.string.repo_installer_review_type,
            inspection.projectType.toUpperCase(Locale.ROOT)));
        message.append("\n").append(getString(R.string.repo_installer_review_branch,
            inspection.defaultBranch));
        message.append("\n").append(getString(R.string.repo_installer_review_files,
            inspection.inspectedFiles));
        message.append("\n").append(getString(R.string.repo_installer_review_key_files,
            inspection.keyFilesRead));
        if (!inspection.launchSummary.isEmpty())
            message.append("\n").append(getString(R.string.repo_installer_review_launch,
                inspection.launchSummary));
        if (!inspection.port.isEmpty())
            message.append("\n").append(getString(R.string.repo_installer_review_port,
                inspection.port));

        message.append("\n\n").append(getString(R.string.repo_installer_restriction_warning));
        for (String warning : inspection.warnings)
            message.append("\n• ").append(warning);

        new AlertDialog.Builder(this)
            .setTitle(R.string.repo_installer_confirm_title)
            .setMessage(message.toString())
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.repo_installer_confirm_install,
                (dialog, which) -> launchInstall(inspection))
            .show();
    }

    private void launchInstall(RepositoryInspection inspection) {
        try {
            File directory = getInstallerDirectory();
            if (!directory.isDirectory() && !directory.mkdirs())
                throw new IOException("Could not create the private repository-installer folder.");

            File script = new File(directory, "install-repository.sh");
            writeInstallerScript(script);

            String workspace = getWritableWorkspace();
            Uri executable = new Uri.Builder()
                .scheme(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE)
                .path(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash")
                .build();

            Intent execute = new Intent(
                TermuxConstants.TERMUX_APP.TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, executable);
            execute.setClass(this, TermuxService.class);
            execute.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_ARGUMENTS,
                new String[] {
                    script.getAbsolutePath(),
                    inspection.canonicalUrl,
                    inspection.defaultBranch,
                    inspection.repoSlug,
                    inspection.projectType,
                    inspection.startScript,
                    inspection.port,
                    inspection.mainFile,
                    inspection.requirementsFile,
                    Boolean.toString(inspection.hasInstallerScript),
                    workspace,
                    inspection.workingDirectory
                });
            execute.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_WORKDIR,
                TermuxConstants.TERMUX_HOME_DIR_PATH);
            execute.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_RUNNER,
                Runner.TERMINAL_SESSION.getName());
            execute.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_SESSION_ACTION,
                String.valueOf(TermuxConstants.TERMUX_APP.TERMUX_SERVICE
                    .VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY));
            execute.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_COMMAND_LABEL,
                "Repository: " + inspection.fullName);
            execute.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_COMMAND_DESCRIPTION,
                "Clone the selected public GitHub repository, install its detected dependencies, and launch its supported terminal or HTTP entry point.");

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(execute);
            else startService(execute);

            startActivity(new Intent(this, TermuxActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
        } catch (Exception error) {
            showMessage(getString(R.string.repo_installer_launch_failed, safeMessage(error)));
        }
    }

    private RepositoryInspection inspectRepository(RepoCoordinates coordinates) throws Exception {
        JSONObject repository = getJson("https://api.github.com/repos/" +
            coordinates.owner + "/" + coordinates.repo);
        if (repository.optBoolean("private", true))
            throw new IOException("Only public GitHub repositories are supported.");
        if (repository.optBoolean("disabled", false))
            throw new IOException("This GitHub repository is disabled.");

        RepositoryInspection result = new RepositoryInspection();
        result.owner = coordinates.owner;
        result.repo = coordinates.repo;
        result.fullName = repository.optString("full_name",
            coordinates.owner + "/" + coordinates.repo);
        result.repoSlug = sanitizeSlug(coordinates.owner + "-" + coordinates.repo);
        result.canonicalUrl = "https://github.com/" + coordinates.owner + "/" +
            coordinates.repo + ".git";
        result.defaultBranch = repository.optString("default_branch", "main");
        result.description = repository.optString("description", "");
        JSONObject license = repository.optJSONObject("license");
        result.licenseName = license == null ? "Not declared by GitHub" :
            license.optString("name", "Not declared by GitHub");
        result.archived = repository.optBoolean("archived", false);
        if (result.archived)
            result.warnings.add("The repository is archived and may contain outdated dependencies.");
        if ("Not declared by GitHub".equals(result.licenseName))
            result.warnings.add("No public repository licence was detected; check the owner's terms before reusing the code.");

        String treeUrl = "https://api.github.com/repos/" + coordinates.owner + "/" +
            coordinates.repo + "/git/trees/" + Uri.encode(result.defaultBranch) + "?recursive=1";
        JSONObject treeResponse = getJson(treeUrl);
        JSONArray tree = treeResponse.optJSONArray("tree");
        if (tree == null) throw new IOException("GitHub did not return a repository file tree.");

        Set<String> paths = new LinkedHashSet<>();
        for (int i = 0; i < tree.length(); i++) {
            JSONObject item = tree.optJSONObject(i);
            if (item == null || !"blob".equals(item.optString("type"))) continue;
            String path = item.optString("path", "");
            if (!path.isEmpty()) paths.add(path);
        }
        result.inspectedFiles = paths.size();
        if (treeResponse.optBoolean("truncated", false))
            result.warnings.add("GitHub truncated the file-tree response; only the visible file list was inspected.");

        MapFiles readFiles = new MapFiles();
        String[] importantNames = {
            "README.md", "README", "package.json", "requirements.txt", "pyproject.toml",
            "go.mod", "Cargo.toml", "composer.json", "Makefile", "install.sh",
            "Dockerfile", "Procfile", "index.html", "LICENSE", "LICENSE.md",
            "NOTICE", "SECURITY.md", "CONTRIBUTING.md", "setup.py", "CMakeLists.txt"
        };
        for (String name : importantNames) {
            String match = findCandidatePath(paths, name);
            if (match == null) continue;
            String body = getRepositoryFile(coordinates, result.defaultBranch, match);
            readFiles.put(match, body);
        }

        result.keyFilesRead = readFiles.size();
        result.readme = readFiles.findByName("README.md");
        if (result.readme.isEmpty()) result.readme = readFiles.findByName("README");
        result.hasInstallerScript = !readFiles.findByName("install.sh").isEmpty();
        result.projectType = "generic";
        result.startScript = "";
        result.mainFile = "";
        result.requirementsFile = "";
        result.port = detectPort(result.readme);
        result.launchSummary = "";

        String packageJson = readFiles.findByName("package.json");
        if ("microsoft".equalsIgnoreCase(result.owner) &&
            "vscode".equalsIgnoreCase(result.repo)) {
            result.projectType = "vscode-web";
            result.launchSummary = "https://vscode.dev/github/microsoft/vscode";
        } else if (!packageJson.isEmpty()) {
            JSONObject packageObject = new JSONObject(packageJson);
            JSONObject scripts = packageObject.optJSONObject("scripts");
            result.projectType = "node";
            result.workingDirectory = parentDirectory(readFiles.pathByName("package.json"));
            if (scripts != null) {
                result.startScript = selectStartScript(scripts);
                if (!result.startScript.isEmpty()) {
                    result.launchSummary = "npm run " + result.startScript;
                }
            }
            if (containsRestrictedCli(packageJson))
                result.ageRestrictedService = true;
        } else if (readFiles.hasName("requirements.txt") ||
            readFiles.hasName("pyproject.toml")) {
            result.projectType = "python";
            String requirementsPath = readFiles.pathByName("requirements.txt");
            String pyprojectPath = readFiles.pathByName("pyproject.toml");
            result.workingDirectory = parentDirectory(
                !requirementsPath.isEmpty() ? requirementsPath : pyprojectPath);
            if (requirementsPath.isEmpty()) requirementsPath = pyprojectPath;
            result.requirementsFile = relativeToDirectory(requirementsPath, result.workingDirectory);
            result.mainFile = findPythonEntrypoint(paths, result.workingDirectory);
            if (!result.mainFile.isEmpty())
                result.launchSummary = "python " + result.mainFile;
        } else if (readFiles.hasName("go.mod")) {
            result.projectType = "go";
            result.workingDirectory = parentDirectory(readFiles.pathByName("go.mod"));
            result.mainFile = paths.contains(joinPath(result.workingDirectory, "main.go")) ? "main.go" : "";
            if (!result.mainFile.isEmpty()) result.launchSummary = "go build and run";
        } else if (readFiles.hasName("Cargo.toml")) {
            result.projectType = "rust";
            result.workingDirectory = parentDirectory(readFiles.pathByName("Cargo.toml"));
            result.launchSummary = "cargo run --release";
        } else if (readFiles.hasName("setup.py")) {
            result.projectType = "python";
            result.workingDirectory = parentDirectory(readFiles.pathByName("setup.py"));
            result.mainFile = findPythonEntrypoint(paths, result.workingDirectory);
            result.launchSummary = "pip install .";
        } else if (readFiles.hasName("CMakeLists.txt")) {
            result.projectType = "cmake";
            result.workingDirectory = parentDirectory(readFiles.pathByName("CMakeLists.txt"));
            result.launchSummary = "cmake configure and build";
        } else if (readFiles.hasName("composer.json")) {
            result.projectType = "php";
            result.workingDirectory = parentDirectory(readFiles.pathByName("composer.json"));
            result.launchSummary = "composer install";
        } else if (readFiles.hasName("Makefile")) {
            result.projectType = "make";
            result.workingDirectory = parentDirectory(readFiles.pathByName("Makefile"));
            result.launchSummary = "make";
        } else if (readFiles.hasName("index.html")) {
            result.projectType = "static";
            result.workingDirectory = parentDirectory(readFiles.pathByName("index.html"));
            result.launchSummary = "Python HTTP server";
            if (result.port.isEmpty()) result.port = "8080";
        } else if (result.hasInstallerScript) {
            result.projectType = "script";
            result.workingDirectory = parentDirectory(readFiles.pathByName("install.sh"));
            result.launchSummary = "bash install.sh";
        }

        // Check every manifest, README, installer and build file that was read,
        // not just the repository name, so a fork cannot hide a restricted CLI in install.sh.
        if (containsRestrictedCli(result.fullName + "\n" + result.description + "\n" +
            result.readme + "\n" + readFiles.allText()))
            result.ageRestrictedService = true;

        if (result.hasInstallerScript)
            result.warnings.add("The repository contains install.sh. It may run arbitrary commands with the Termux user's permissions.");
        if (result.projectType.equals("node"))
            result.warnings.add("npm install may execute lifecycle scripts and install transitive packages.");
        if (result.projectType.equals("vscode-web"))
            result.warnings.add("The Microsoft VS Code repository is source code, not a ready-to-run local HTTP server. The official browser editor URL is provided; no local VS Code server is built.");
        if (result.projectType.equals("cmake"))
            result.warnings.add("Native compilation may need Android/ARM64-specific patches and dependencies.");
        if (result.projectType.equals("python"))
            result.warnings.add("Python dependencies may execute build hooks or install native code.");
        if (result.projectType.equals("go") || result.projectType.equals("rust"))
            result.warnings.add("The build downloads and compiles third-party source dependencies.");
        if (result.projectType.equals("generic"))
            result.warnings.add("No supported package manifest was detected; the source will be cloned and the README left available for manual setup.");

        if (result.port.isEmpty() && !result.startScript.isEmpty())
            result.port = "3000";
        if (result.port.isEmpty() && result.projectType.equals("php"))
            result.port = "8000";

        return result;
    }

    private static boolean containsRestrictedCli(String source) {
        String text = source == null ? "" : source.toLowerCase(Locale.ROOT);
        return text.contains("@anthropic-ai/claude-code") ||
            text.contains("anthropics/claude-code") ||
            text.contains("claude code") ||
            text.contains("google-antigravity") ||
            text.contains("google/antigravity") ||
            text.contains("antigravity-cli") ||
            text.contains("antigravity");
    }

    private static String selectStartScript(JSONObject scripts) {
        String[] choices = {"dev", "start", "serve", "watch-web", "preview"};
        for (String choice : choices) {
            String command = scripts.optString(choice, "");
            if (!command.isEmpty() && SAFE_SCRIPT_NAME.matcher(choice).matches()) return choice;
        }
        return "";
    }

    private static String findPythonEntrypoint(Set<String> paths, String workDirectory) {
        String[] candidates = {"main.py", "app.py", "server.py", "manage.py"};
        for (String candidate : candidates) {
            if (paths.contains(joinPath(workDirectory, candidate))) return candidate;
        }
        return "";
    }

    private static String parentDirectory(String path) {
        if (path == null || path.isEmpty() || !path.contains("/")) return "";
        return path.substring(0, path.lastIndexOf('/'));
    }

    private static String joinPath(String directory, String child) {
        return directory == null || directory.isEmpty() ? child : directory + "/" + child;
    }

    private static String relativeToDirectory(String path, String directory) {
        if (path == null || path.isEmpty()) return "";
        if (directory == null || directory.isEmpty()) return path;
        String prefix = directory + "/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static String detectPort(String readme) {
        if (readme == null || readme.isEmpty()) return "";
        Matcher matcher = PORT_PATTERN.matcher(readme);
        while (matcher.find()) {
            String number = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            try {
                int port = Integer.parseInt(number);
                if (port >= 1024 && port <= 65535) return Integer.toString(port);
            } catch (NumberFormatException ignored) {}
        }
        return "";
    }

    private static String findCandidatePath(Set<String> paths, String fileName) {
        String best = null;
        for (String path : paths) {
            if (!path.equals(fileName) && !path.endsWith("/" + fileName)) continue;
            if (!SAFE_PROJECT_FILE.matcher(path).matches()) continue;
            if (path.equals(fileName)) return path;
            if (best == null || path.length() < best.length()) best = path;
        }
        return best;
    }

    private static JSONObject getJson(String address) throws org.json.JSONException, IOException {
        return new JSONObject(httpGet(address, MAX_API_RESPONSE_BYTES));
    }

    private static String getRepositoryFile(RepoCoordinates coordinates,
                                            String branch, String path) throws org.json.JSONException, IOException {
        StringBuilder encodedPath = new StringBuilder();
        String[] segments = path.split("/");
        for (String segment : segments) {
            if (encodedPath.length() > 0) encodedPath.append('/');
            encodedPath.append(Uri.encode(segment));
        }
        String address = "https://api.github.com/repos/" + coordinates.owner + "/" +
            coordinates.repo + "/contents/" + encodedPath + "?ref=" + Uri.encode(branch);
        JSONObject response = getJson(address);
        if (!"base64".equalsIgnoreCase(response.optString("encoding")))
            return response.optString("content", "");
        String encoded = response.optString("content", "").replaceAll("\\s", "");
        byte[] decoded;
        try {
            decoded = Base64.decode(encoded, Base64.DEFAULT);
        } catch (IllegalArgumentException error) {
            throw new IOException("GitHub returned an unreadable source file: " + path, error);
        }
        if (decoded.length > MAX_SOURCE_FILE_BYTES)
            throw new IOException("Source file is too large to inspect safely: " + path);
        return new String(decoded, StandardCharsets.UTF_8);
    }

    private static String httpGet(String address, int maxBytes) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(25000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        connection.setRequestProperty("User-Agent", "Termux-Repository-Installer");
        try {
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) throw new IOException("GitHub returned HTTP " + code + ".");
            String body = readBounded(stream, maxBytes);
            if (code < 200 || code >= 300) {
                String detail = body.length() > 600 ? body.substring(0, 600) : body;
                throw new IOException("GitHub HTTP " + code + ": " + detail);
            }
            return body;
        } finally {
            connection.disconnect();
        }
    }

    private static String readBounded(InputStream source, int limit) throws IOException {
        try (InputStream input = new BufferedInputStream(source);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int count;
            int total = 0;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > limit) throw new IOException("GitHub response exceeded the inspection limit.");
                output.write(buffer, 0, count);
            }
            return output.toString("UTF-8");
        }
    }

    private static RepoCoordinates parseRepositoryUrl(String value) throws IOException {
        String input = value == null ? "" : value.trim();
        Matcher matcher = GITHUB_URL.matcher(input);
        if (!matcher.matches())
            throw new IOException("Paste a public GitHub URL in the form https://github.com/owner/repository");
        String owner = matcher.group(1);
        String repo = matcher.group(2);
        if (owner.equals(".") || owner.equals("..") || repo.equals(".") || repo.equals(".."))
            throw new IOException("The owner or repository name is invalid.");
        return new RepoCoordinates(owner, repo);
    }

    private File getInstallerDirectory() throws IOException {
        File directory = new File(TermuxConstants.TERMUX_HOME_DIR,
            ".termux/repo-installer");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Could not create repository-installer storage.");
        return directory;
    }

    private String getWritableWorkspace() {
        try {
            File homeProjects = new File(TermuxConstants.TERMUX_HOME_DIR, "projects");
            String path = com.termux.app.storage.SdCardStorageManager.getWorkspacePath(this);
            if (path != null &&
                com.termux.app.storage.SdCardStorageManager.verifyConfiguredWorkspace(this)) {
                File workspace = new File(path, "Projects");
                if ((!workspace.isDirectory() && workspace.mkdirs()) &&
                    workspace.isDirectory() && workspace.canWrite())
                    return workspace.getAbsolutePath();
                if (workspace.isDirectory() && workspace.canWrite())
                    return workspace.getAbsolutePath();
            }
            if (!homeProjects.isDirectory() && !homeProjects.mkdirs()) return homeProjects.getAbsolutePath();
            return homeProjects.getAbsolutePath();
        } catch (Exception ignored) {
            return new File(TermuxConstants.TERMUX_HOME_DIR, "projects").getAbsolutePath();
        }
    }

    private void writeInstallerScript(File script) throws IOException {
        String content = installerScript();
        if (script.exists()) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(script), StandardCharsets.UTF_8))) {
                if (!"#!/data/data/com.termux/files/usr/bin/bash".equals(reader.readLine()) ||
                    !"# Generated by Termux Repository Installer.".equals(reader.readLine()))
                    throw new IOException("A file already exists at the repository-installer path and is not managed by this feature. It was left untouched.");
            }
        }
        File temporary = new File(script.getParentFile(), ".install-repository.tmp");
        try (FileOutputStream output = new FileOutputStream(temporary, false)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        if (script.exists() && !script.delete()) {
            temporary.delete();
            throw new IOException("Could not replace the previous repository installer.");
        }
        if (!temporary.renameTo(script)) {
            temporary.delete();
            throw new IOException("Could not activate the repository installer.");
        }
        script.setExecutable(true, true);
    }

    private static String installerScript() {
        return "#!/data/data/com.termux/files/usr/bin/bash\n" +
            "# Generated by Termux Repository Installer.\n" +
            "set -Eeuo pipefail\n" +
            "REPO_URL=\"$1\"; BRANCH=\"$2\"; NAME=\"$3\"; TYPE=\"$4\"\n" +
            "START_SCRIPT=\"$5\"; PORT=\"$6\"; MAIN_FILE=\"$7\"; REQUIREMENTS=\"$8\"\n" +
            "HAS_INSTALLER=\"$9\"; PROJECT_ROOT=\"${10}\"; WORKDIR=\"${11}\"\n" +
            "TARGET=\"$PROJECT_ROOT/$NAME\"\n" +
            "mkdir -p \"$PROJECT_ROOT\"\n" +
            "if [ -e \"$TARGET\" ] && [ ! -d \"$TARGET/.git\" ]; then\n" +
            "  echo \"A non-Git folder already exists at $TARGET; it was not changed.\"\n" +
            "  exit 3\n" +
            "fi\n" +
            "pkg update -y\n" +
            "pkg install -y git\n" +
            "if [ -d \"$TARGET/.git\" ]; then\n" +
            "  REMOTE=\"$(git -C \"$TARGET\" remote get-url origin 2>/dev/null || true)\"\n" +
            "  REMOTE_CLEAN=\"$(printf '%s' \"$REMOTE\" | sed 's/\\.git$//')\"\n" +
            "  REPO_CLEAN=\"$(printf '%s' \"$REPO_URL\" | sed 's/\\.git$//')\"\n" +
            "  if [ \"$REMOTE_CLEAN\" != \"$REPO_CLEAN\" ]; then echo \"Existing project belongs to another GitHub remote; it was not changed.\"; exit 3; fi\n" +
            "  git -C \"$TARGET\" pull --ff-only origin \"$BRANCH\"\n" +
            "else\n" +
            "  git clone --depth 1 --branch \"$BRANCH\" -- \"$REPO_URL\" \"$TARGET\"\n" +
            "fi\n" +
            "cd \"$TARGET\"\n" +
            "if [ -n \"$WORKDIR\" ]; then cd \"$WORKDIR\"; fi\n" +
            "case \"$TYPE\" in\n" +
            "  node)\n" +
            "    pkg install -y nodejs-lts\n" +
            "    npm install --no-audit --no-fund\n" +
            "    if [ -n \"$START_SCRIPT\" ]; then\n" +
            "      echo \"Web/app server: http://127.0.0.1:$PORT\"\n" +
            "      exec npm run \"$START_SCRIPT\" -- --host 0.0.0.0\n" +
            "    fi\n" +
            "    echo \"Dependencies installed. No start/dev/serve script was detected.\"\n" +
            "    echo \"Project: $TARGET\"\n" +
            "    ;;\n" +
            "  python)\n" +
            "    pkg install -y python\n" +
            "    python -m venv .venv\n" +
            "    if [ -n \"$REQUIREMENTS\" ]; then .venv/bin/pip install -r \"$REQUIREMENTS\"; elif [ -f pyproject.toml ] || [ -f setup.py ]; then .venv/bin/pip install .; fi\n" +
            "    if [ -n \"$MAIN_FILE\" ] && [ -f \"$MAIN_FILE\" ]; then exec .venv/bin/python \"$MAIN_FILE\"; fi\n" +
            "    echo \"Python dependencies installed. Review the README for the project entry point.\"\n" +
            "    ;;\n" +
            "  go)\n" +
            "    pkg install -y golang\n" +
            "    go mod download\n" +
            "    if [ -f main.go ]; then go build -o \"$PREFIX/bin/$NAME\" . && exec \"$PREFIX/bin/$NAME\"; fi\n" +
            "    go build ./...\n" +
            "    echo \"Go packages built. No root main.go entry point was detected.\"\n" +
            "    ;;\n" +
            "  rust)\n" +
            "    pkg install -y rust\n" +
            "    cargo build --release\n" +
            "    exec cargo run --release\n" +
            "    ;;\n" +
            "  vscode-web)\n" +
            "    echo \"VS Code for the Web: https://vscode.dev/github/microsoft/vscode\"\n" +
            "    echo \"Copy that HTTPS URL into Chrome. The cloned repository remains at: $TARGET\"\n" +
            "    ;;\n" +
            "  cmake)\n" +
            "    pkg install -y cmake clang\n" +
            "    cmake -S . -B build\n" +
            "    cmake --build build\n" +
            "    ;;\n" +
            "  php)\n" +
            "    pkg install -y php composer\n" +
            "    composer install --no-interaction\n" +
            "    if [ -f public/index.php ]; then echo \"Open in Chrome: http://127.0.0.1:$PORT\"; exec php -S 0.0.0.0:$PORT -t public; fi\n" +
            "    if [ -f index.php ]; then echo \"Open in Chrome: http://127.0.0.1:$PORT\"; exec php -S 0.0.0.0:$PORT; fi\n" +
            "    echo \"PHP dependencies installed. Review the README for the application entry point.\"\n" +
            "    ;;\n" +
            "  make)\n" +
            "    pkg install -y make clang\n" +
            "    make\n" +
            "    if grep -qE '^run[[:space:]]*:' Makefile; then exec make run; fi\n" +
            "    echo \"Build completed. Review the README for the run command.\"\n" +
            "    ;;\n" +
            "  static)\n" +
            "    pkg install -y python\n" +
            "    echo \"Open in Chrome: http://127.0.0.1:$PORT\"\n" +
            "    exec python -m http.server \"$PORT\" --bind 0.0.0.0\n" +
            "    ;;\n" +
            "  script)\n" +
            "    if [ \"$HAS_INSTALLER\" = \"true\" ] && [ -f install.sh ]; then bash ./install.sh; else echo \"No install.sh was available.\"; fi\n" +
            "    ;;\n" +
            "  *)\n" +
            "    if [ \"$HAS_INSTALLER\" = \"true\" ] && [ -f install.sh ]; then bash ./install.sh; else echo \"No supported manifest was found. Read the project README and follow its Termux-compatible instructions.\"; fi\n" +
            "    ;;\n" +
            "esac\n";
    }

    private void saveRepositoryUrl(String url) throws IOException {
        File directory = getInstallerDirectory();
        File store = new File(directory, "saved-repositories.txt");
        LinkedHashSet<String> saved = new LinkedHashSet<>(readSavedUrls(store));
        saved.add(url);
        AtomicFile atomic = new AtomicFile(store);
        FileOutputStream output = atomic.startWrite();
        boolean completed = false;
        try {
            for (String item : saved) {
                output.write(item.getBytes(StandardCharsets.UTF_8));
                output.write('\n');
            }
            output.getFD().sync();
            atomic.finishWrite(output);
            completed = true;
        } finally {
            if (!completed) atomic.failWrite(output);
        }
    }

    private List<String> readSavedUrls(File store) throws IOException {
        List<String> urls = new ArrayList<>();
        if (!store.isFile()) return urls;
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(store));
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            int total = 0;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > 512 * 1024) throw new IOException("Saved repository list is too large.");
                output.write(buffer, 0, count);
            }
            String text = output.toString("UTF-8");
            for (String line : text.split("\\r?\\n")) {
                String item = line.trim();
                if (!item.isEmpty()) urls.add(item);
            }
        }
        return urls;
    }

    private void refreshSavedList() {
        if (savedList == null) return;
        savedList.removeAllViews();
        try {
            File store = new File(getInstallerDirectory(), "saved-repositories.txt");
            List<String> saved = readSavedUrls(store);
            if (saved.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText(R.string.repo_installer_saved_empty);
                savedList.addView(empty, params());
                return;
            }
            for (String url : saved) {
                TextView item = new TextView(this);
                item.setText(url);
                item.setTextSize(13);
                item.setPadding(0, dp(8), 0, dp(8));
                item.setOnClickListener(view -> repositoryInput.setText(url));
                savedList.addView(item, params());
            }
        } catch (Exception error) {
            TextView failed = new TextView(this);
            failed.setText(getString(R.string.repo_installer_saved_read_error, safeMessage(error)));
            savedList.addView(failed, params());
        }
    }

    private static String sanitizeSlug(String repo) {
        return repo.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private void setBusy(boolean busy, int messageId) {
        installButton.setEnabled(!busy);
        saveButton.setEnabled(!busy);
        if (messageId != 0) statusText.setText(messageId);
    }

    private void showMessage(String message) {
        new AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty()
            ? error.getClass().getSimpleName() : message;
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private LinearLayout.LayoutParams params() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static final class RepoCoordinates {
        final String owner;
        final String repo;
        RepoCoordinates(String owner, String repo) {
            this.owner = owner;
            this.repo = repo;
        }
    }

    private static final class RepositoryInspection {
        String owner = "";
        String repo = "";
        String repoSlug = "";
        String fullName = "";
        String canonicalUrl = "";
        String defaultBranch = "main";
        String description = "";
        String projectType = "generic";
        String startScript = "";
        String port = "";
        String mainFile = "";
        String requirementsFile = "";
        String workingDirectory = "";
        String launchSummary = "";
        String readme = "";
        int inspectedFiles;
        int keyFilesRead;
        String licenseName = "Not declared by GitHub";
        boolean archived;
        boolean hasInstallerScript;
        boolean ageRestrictedService;
        final List<String> warnings = new ArrayList<>();
    }

    private static final class MapFiles {
        private final java.util.LinkedHashMap<String, String> files =
            new java.util.LinkedHashMap<>();

        void put(String path, String content) { files.put(path, content); }
        int size() { return files.size(); }
        boolean hasName(String name) { return !pathByName(name).isEmpty(); }
        String pathByName(String name) {
            for (String path : files.keySet())
                if (path.equals(name) || path.endsWith("/" + name)) return path;
            return "";
        }
        String findByName(String name) {
            String path = pathByName(name);
            return path.isEmpty() ? "" : files.get(path);
        }
        String allText() {
            StringBuilder text = new StringBuilder();
            for (String content : files.values()) text.append(content).append('\n');
            return text.toString();
        }
    }
}
