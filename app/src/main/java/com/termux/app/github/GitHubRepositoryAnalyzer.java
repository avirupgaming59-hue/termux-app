package com.termux.app.github;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads GitHub repository metadata, README and recognized root manifests before installation.
 * Only public github.com repositories are accepted. Repository scripts are inspected as text;
 * this class never executes downloaded code.
 */
public final class GitHubRepositoryAnalyzer {
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 25000;
    private static final int MAX_JSON_BYTES = 5 * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = 768 * 1024;
    private static final int MAX_TREE_ENTRIES = 20000;

    private static final String[] RELEVANT_NAMES = {
        "README.md", "package.json", "package-lock.json", "npm-shrinkwrap.json",
        "yarn.lock", "pnpm-lock.yaml", "requirements.txt", "pyproject.toml",
        "setup.py", "go.mod", "Cargo.toml", "Makefile", "CMakeLists.txt",
        "index.html", "install.sh", "Dockerfile"
    };

    private GitHubRepositoryAnalyzer() {}

    public static Analysis analyze(String rawUrl) throws IOException, JSONException {
        RepositoryAddress address = parseRepositoryUrl(rawUrl);
        String apiBase = "https://api.github.com/repos/" + address.owner + "/" + address.repository;
        JSONObject metadata = getJson(apiBase);
        if (metadata.optBoolean("private", false))
            throw new IOException("Private repositories are not supported by this public-repository scanner.");

        String fullName = metadata.optString("full_name", address.owner + "/" + address.repository);
        String branch = address.branch.isEmpty()
            ? metadata.optString("default_branch", "main") : address.branch;
        String description = metadata.optString("description", "");
        String cloneUrl = metadata.optString("clone_url",
            "https://github.com/" + address.owner + "/" + address.repository + ".git");

        JSONObject branchCommit = getJson(apiBase + "/commits/" + encodePath(branch));
        String commitSha = branchCommit.optString("sha", "");
        if (!commitSha.matches("[0-9a-fA-F]{40}"))
            throw new IOException("GitHub did not resolve the selected branch to a commit.");

        JSONObject treeResponse = getJson(apiBase + "/git/trees/" + commitSha + "?recursive=1");
        JSONArray entries = treeResponse.optJSONArray("tree");
        if (entries == null) throw new IOException("GitHub did not return the repository file tree.");

        Map<String, BlobInfo> relevant = new LinkedHashMap<>();
        List<String> displayedPaths = new ArrayList<>();
        int inspected = Math.min(entries.length(), MAX_TREE_ENTRIES);
        for (int i = 0; i < inspected; i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null || !"blob".equals(entry.optString("type"))) continue;
            String path = entry.optString("path", "");
            if (path.isEmpty()) continue;
            if (displayedPaths.size() < 60) displayedPaths.add(path);

            String baseName = path.substring(path.lastIndexOf('/') + 1);
            if (isRelevantManifest(path, baseName)) {
                relevant.put(path, new BlobInfo(entry.optString("sha", ""),
                    entry.optLong("size", 0L), baseName));
            }
        }

        if (relevant.size() > 24)
            throw new IOException("This repository has too many setup manifests to inspect safely.");

        boolean hasNpmLock = hasNpmLockFile(relevant.keySet());
        Map<String, String> textFiles = new LinkedHashMap<>();
        for (Map.Entry<String, BlobInfo> item : relevant.entrySet()) {
            BlobInfo blob = item.getValue();
            if (blob.sha.isEmpty() || blob.size <= 0L || blob.size > MAX_TEXT_BYTES) continue;
            String text = getBlobText(apiBase + "/git/blobs/" + blob.sha, blob.size);
            if (text != null) textFiles.put(item.getKey(), text);
        }

        String readme = findTextByName(textFiles, "README.md");
        String packagePath = findManifestPath(textFiles, "package.json");
        String requirementsPath = findManifestPath(textFiles, "requirements.txt");
        String pyprojectPath = findManifestPath(textFiles, "pyproject.toml");
        String goPath = findManifestPath(textFiles, "go.mod");
        String cargoPath = findManifestPath(textFiles, "Cargo.toml");
        String makePath = findManifestPath(textFiles, "Makefile");
        String cmakePath = findManifestPath(textFiles, "CMakeLists.txt");
        String installScriptPath = findManifestPath(textFiles, "install.sh");
        String htmlPath = findManifestPath(textFiles, "index.html");

        String type = "SOURCE_ONLY";
        String packageName = "";
        String startScript = "";
        int port = 3000;
        boolean hasLock = hasNpmLock;
        boolean hasAlternativeLock = hasAlternativeNodeLock(relevant.keySet());
        String packageText = packagePath.isEmpty() ? "" : textFiles.get(packagePath);

        if (!packagePath.isEmpty()) {
            JSONObject packageJson = new JSONObject(packageText);
            packageName = packageJson.optString("name", address.repository);
            JSONObject scripts = packageJson.optJSONObject("scripts");
            if (scripts != null) {
                if (scripts.has("dev")) startScript = "dev";
                else if (scripts.has("start")) startScript = "start";
                else if (scripts.has("serve")) startScript = "serve";
            }
            port = detectPort(readme, packageText,
                containsAny(fullName, "code-server", "openvscode", "vscode-web") ? 8080 : 3000);
            if (!hasAlternativeLock) {
                if (!startScript.isEmpty()) type = "NODE_WEB";
                else type = "NODE_PACKAGE";
            }
        } else if (!requirementsPath.isEmpty()) {
            type = "PYTHON";
        } else if (!htmlPath.isEmpty() || readme.toLowerCase(Locale.ROOT).contains("http.server")) {
            type = "STATIC_WEB";
            port = 8080;
        } else if (!goPath.isEmpty() || !cargoPath.isEmpty() ||
            !makePath.isEmpty() || !cmakePath.isEmpty()) {
            type = "SOURCE_ONLY";
        }

        boolean hasManualInstaller = hasFileNamed(relevant.keySet(), "install.sh");
        boolean treeTruncated = treeResponse.optBoolean("truncated", false) ||
            entries.length() > MAX_TREE_ENTRIES;

        Analysis result = new Analysis();
        result.owner = address.owner;
        result.repository = address.repository;
        result.fullName = fullName;
        result.branch = branch;
        result.cloneUrl = cloneUrl;
        result.description = description;
        result.type = type;
        result.packageName = packageName;
        result.startScript = startScript;
        result.port = port;
        result.hasLockFile = hasLock;
        result.hasManualInstaller = hasManualInstaller;
        result.treeTruncated = treeTruncated;
        result.readme = readme == null ? "" : readme;
        result.manifestPaths = new ArrayList<>(textFiles.keySet());
        result.displayedPaths = displayedPaths;
        result.mainManifestPath = !packagePath.isEmpty() ? packagePath :
            !requirementsPath.isEmpty() ? requirementsPath :
            !pyprojectPath.isEmpty() ? pyprojectPath :
            !htmlPath.isEmpty() ? htmlPath : "";
        result.entryPoint = detectPythonEntryPoint(displayedPaths);
        result.summary = buildSummary(result, goPath, cargoPath, makePath, cmakePath);
        return result;
    }

    private static String buildSummary(Analysis analysis, String go, String cargo,
                                       String make, String cmake) {
        StringBuilder summary = new StringBuilder();
        summary.append(analysis.fullName).append(" · branch ").append(analysis.branch).append('\n');
        if (!analysis.description.isEmpty()) summary.append(analysis.description).append('\n');
        summary.append("Detected type: ").append(analysis.type).append('\n');
        if (!analysis.mainManifestPath.isEmpty())
            summary.append("Manifest: ").append(analysis.mainManifestPath).append('\n');
        if (!analysis.startScript.isEmpty())
            summary.append("Launch script: npm run ").append(analysis.startScript)
                .append(" · port ").append(analysis.port).append('\n');
        if (!analysis.entryPoint.isEmpty())
            summary.append("Python entry point: ").append(analysis.entryPoint).append('\n');
        if (analysis.hasManualInstaller)
            summary.append("Manual install script detected. It will be read but never auto-executed.\n");
        if (!go.isEmpty() || !cargo.isEmpty() || !make.isEmpty() || !cmake.isEmpty())
            summary.append("Native build files detected. Large compiler/toolchain installation is not automatic.\n");
        if (analysis.treeTruncated)
            summary.append("GitHub's recursive tree was truncated; only recognized manifests and the listed paths were inspected.\n");
        summary.append("No repository script has been executed during analysis.");
        return summary.toString();
    }

    private static String detectPythonEntryPoint(List<String> paths) {
        for (String candidate : new String[] {"main.py", "app.py", "run.py"}) {
            for (String path : paths) if (candidate.equals(path)) return candidate;
        }
        return "";
    }

    private static boolean hasFileNamed(java.util.Set<String> files, String name) {
        for (String path : files) {
            if (name.equalsIgnoreCase(path.substring(path.lastIndexOf('/') + 1))) return true;
        }
        return false;
    }

    private static boolean hasAlternativeNodeLock(java.util.Set<String> files) {
        for (String path : files) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            if ("yarn.lock".equals(name) || "pnpm-lock.yaml".equals(name)) return true;
        }
        return false;
    }

    private static boolean hasNpmLockFile(java.util.Set<String> files) {
        for (String path : files) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            if ("package-lock.json".equals(name) || "npm-shrinkwrap.json".equals(name)) return true;
        }
        return false;
    }

    private static boolean hasLockFile(Map<String, String> files) {
        for (String path : files.keySet()) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            if ("package-lock.json".equals(name) || "npm-shrinkwrap.json".equals(name)) return true;
        }
        return false;
    }

    private static boolean isRelevantManifest(String path, String name) {
        if (path.indexOf('/') >= 0 &&
            !(path.startsWith("client/") || path.startsWith("frontend/") ||
              path.startsWith("web/") || path.startsWith("app/") ||
              path.startsWith("server/"))) return false;
        for (String candidate : RELEVANT_NAMES) if (candidate.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static String findTextByName(Map<String, String> files, String name) {
        for (Map.Entry<String, String> item : files.entrySet()) {
            if (name.equalsIgnoreCase(item.getKey().substring(item.getKey().lastIndexOf('/') + 1)))
                return item.getValue();
        }
        return "";
    }

    private static String findManifestPath(Map<String, String> files, String name) {
        for (String path : files.keySet()) {
            if (name.equalsIgnoreCase(path.substring(path.lastIndexOf('/') + 1))) return path;
        }
        return "";
    }

    private static int detectPort(String readme, String packageJson, int fallback) {
        Pattern[] patterns = {
            Pattern.compile("(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0):([0-9]{2,5})"),
            Pattern.compile("(?:--port(?:=|\\s+)|PORT=)([0-9]{2,5})")
        };
        String text = (readme == null ? "" : readme) + "\n" + packageJson;
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                try {
                    int port = Integer.parseInt(matcher.group(1));
                    if (port >= 1024 && port <= 65535) return port;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return fallback;
    }

    private static boolean containsAny(String text, String... values) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String value : values) if (lower.contains(value)) return true;
        return false;
    }

    private static JSONObject getJson(String url) throws IOException, JSONException {
        byte[] bytes = request(url, MAX_JSON_BYTES);
        return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
    }

    private static String getBlobText(String url, long declaredSize) throws IOException, JSONException {
        if (declaredSize > MAX_TEXT_BYTES) return null;
        JSONObject blob = getJson(url);
        if (!"base64".equalsIgnoreCase(blob.optString("encoding", ""))) return null;
        String encoded = blob.optString("content", "").replace("\n", "").trim();
        byte[] decoded;
        try {
            decoded = Base64.decode(encoded, Base64.DEFAULT);
        } catch (IllegalArgumentException error) {
            return null;
        }
        if (decoded.length > MAX_TEXT_BYTES) return null;
        return new String(decoded, StandardCharsets.UTF_8);
    }

    private static byte[] request(String url, int maxBytes) throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new java.net.URL(url).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "Termux-GitHub-Repo-Installer");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            int status = connection.getResponseCode();
            if (status == 403 || status == 429)
                throw new IOException("GitHub API rate limit reached. Try again later.");
            if (status == 404)
                throw new IOException("Repository or required manifest was not found. Check the public URL.");
            if (status < 200 || status >= 300)
                throw new IOException("GitHub returned HTTP " + status + ".");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (output.size() + read > maxBytes)
                        throw new IOException("GitHub response is larger than the safe inspection limit.");
                    output.write(buffer, 0, read);
                }
                return output.toByteArray();
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static RepositoryAddress parseRepositoryUrl(String raw) throws IOException {
        if (raw == null || raw.trim().isEmpty()) throw new IOException("Paste a GitHub repository URL first.");
        final URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException error) {
            throw new IOException("The repository URL is invalid.");
        }
        String host = uri.getHost();
        if (!"github.com".equalsIgnoreCase(host) && !"www.github.com".equalsIgnoreCase(host))
            throw new IOException("Only public github.com repository URLs are supported.");
        if (!"https".equalsIgnoreCase(uri.getScheme()))
            throw new IOException("Use an https://github.com/owner/repository URL.");
        String[] segments = uri.getPath().split("/");
        if (segments.length < 3 || segments[1].isEmpty() || segments[2].isEmpty())
            throw new IOException("URL format: https://github.com/owner/repository");
        String owner = segments[1];
        String repository = segments[2];
        if (repository.endsWith(".git")) repository = repository.substring(0, repository.length() - 4);
        if (!owner.matches("[A-Za-z0-9_.-]{1,100}") ||
            !repository.matches("[A-Za-z0-9_.-]{1,100}"))
            throw new IOException("The owner or repository name contains unsupported characters.");

        String branch = "";
        if (segments.length >= 5 && "tree".equals(segments[3]))
            branch = segments[4];
        return new RepositoryAddress(owner, repository, branch);
    }

    private static String encodePath(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Exception impossible) {
            return value;
        }
    }

    private static final class RepositoryAddress {
        final String owner, repository, branch;
        RepositoryAddress(String owner, String repository, String branch) {
            this.owner = owner; this.repository = repository; this.branch = branch;
        }
    }

    private static final class BlobInfo {
        final String sha; final long size; final String name;
        BlobInfo(String sha, long size, String name) {
            this.sha = sha; this.size = size; this.name = name;
        }
    }

    public static final class Analysis {
        public String owner;
        public String repository;
        public String fullName;
        public String branch;
        public String cloneUrl;
        public String description;
        public String type;
        public String packageName;
        public String startScript;
        public String mainManifestPath;
        public String entryPoint;
        public String summary;
        public String readme;
        public int port;
        public boolean hasLockFile;
        public boolean hasManualInstaller;
        public boolean treeTruncated;
        public List<String> manifestPaths = new ArrayList<>();
        public List<String> displayedPaths = new ArrayList<>();
    }
}
