package com.termux.app.fragments.settings;

import android.content.Context;
import android.os.SystemClock;

import com.termux.shared.termux.TermuxConstants;
import com.termux.app.security.TermuxSecurityPolicy;
import com.termux.app.storage.TermuxTemporaryStorageManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.io.EOFException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;
import java.util.UUID;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Secure, on-demand installer for the official Nerd Fonts release archives. */
final class NerdFontInstaller {

    private static final String RELEASE_API =
        "https://api.github.com/repos/ryanoasis/nerd-fonts/releases/latest";
    private static final String RELEASE_DOWNLOAD_PREFIX =
        "https://github.com/ryanoasis/nerd-fonts/releases/download/";
    private static final String RAW_GITHUB_PREFIX = "https://raw.githubusercontent.com/";
    private static final int MAX_FONT_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final long MAX_ARCHIVE_BYTES = 128L * 1024L * 1024L;
    private static final long MAX_FONT_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_ARCHIVE_ENTRIES = 20000;
    private static final long MAX_ARCHIVE_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_SFNT_TABLES = 256;
    private static final long FONT_CATALOG_CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final Object FONT_CATALOG_CACHE_LOCK = new Object();
    private static List<FontAsset> cachedLatestFonts;
    private static long cachedLatestFontsAt;

    private NerdFontInstaller() { }

    static final class FontAsset {
        final String name;
        final String displayName;
        final String source;
        final String filename;
        final String downloadUrl;
        final long size;
        final String checksum;
        final String checksumType;
        final boolean archive;

        FontAsset(String name, String displayName, String downloadUrl, long size, String digest) {
            this(name, displayName, "Nerd Fonts", name, downloadUrl, size,
                digest.substring("sha256:".length()).toLowerCase(Locale.ROOT), "sha256", true);
        }

        FontAsset(String name, String displayName, String source, String filename,
                  String downloadUrl, long size, String checksum, String checksumType, boolean archive) {
            this.name = name;
            this.displayName = displayName;
            this.source = source;
            this.filename = filename;
            this.downloadUrl = downloadUrl;
            this.size = size;
            this.checksum = checksum.toLowerCase(Locale.ROOT);
            this.checksumType = checksumType;
            this.archive = archive;
        }
    }

    static List<FontAsset> fetchLatestFonts() throws IOException, JSONException {
        synchronized (FONT_CATALOG_CACHE_LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (cachedLatestFonts != null &&
                now - cachedLatestFontsAt < FONT_CATALOG_CACHE_TTL_MS) {
                return new ArrayList<>(cachedLatestFonts);
            }

            try {
                List<FontAsset> latest = fetchLatestFontsFromNetwork();
                cachedLatestFonts = Collections.unmodifiableList(new ArrayList<>(latest));
                cachedLatestFontsAt = SystemClock.elapsedRealtime();
                return new ArrayList<>(cachedLatestFonts);
            } catch (IOException | JSONException error) {
                // Keep the last verified list usable when GitHub is temporarily unavailable.
                if (cachedLatestFonts != null && !cachedLatestFonts.isEmpty())
                    return new ArrayList<>(cachedLatestFonts);
                throw error;
            }
        }
    }

    private static List<FontAsset> fetchLatestFontsFromNetwork() throws IOException, JSONException {
        HttpURLConnection connection = openConnection(new URL(RELEASE_API), 8000, 12000);
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            int response = connection.getResponseCode();
            if (response < 200 || response >= 300) {
                throw new IOException("Nerd Fonts catalogue request failed: HTTP " + response);
            }

            String json = new String(readLimited(connection.getInputStream(), MAX_CATALOG_BYTES), "UTF-8");
            JSONObject release = new JSONObject(json);
            JSONArray assets = release.optJSONArray("assets");
            if (assets == null) throw new IOException("Nerd Fonts release has no asset list");

            List<FontAsset> fonts = new ArrayList<>();
            for (int i = 0; i < assets.length(); i++) {
                JSONObject item = assets.optJSONObject(i);
                if (item == null) continue;

                String name = item.optString("name", "");
                String url = item.optString("browser_download_url", "");
                long size = item.optLong("size", 0L);
                String digest = item.optString("digest", "");
                if (!isFontFamilyArchive(name)
                    || !isTrustedNerdFontArchiveUrl(url)
                    || !isSafeArchiveSize(size)
                    || !digest.matches("(?i)sha256:[0-9a-f]{64}")) continue;

                String family = name.substring(0, name.length() - 4);
                fonts.add(new FontAsset(name, formatFamilyName(family), url, size, digest));
            }

            Collections.sort(fonts, Comparator.comparing(font -> font.displayName.toLowerCase(Locale.ROOT)));
            return fonts;
        } finally {
            connection.disconnect();
        }
    }

    static boolean isTrustedNerdFontArchiveUrl(String value) {
        if (value == null) return false;
        try {
            URL url = new URL(value);
            return "https".equalsIgnoreCase(url.getProtocol())
                && "github.com".equalsIgnoreCase(url.getHost())
                && url.getUserInfo() == null && url.getPort() == -1
                && url.getQuery() == null && url.getRef() == null
                && url.getPath().matches("/ryanoasis/nerd-fonts/releases/download/[A-Za-z0-9._-]+/[A-Za-z0-9._+-]+\\.zip");
        } catch (Exception error) {
            return false;
        }
    }

    static boolean isTrustedNerdFontArchiveRedirectUrl(String value) {
        if (value == null) return false;
        try {
            URL url = new URL(value);
            String host = url.getHost().toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(url.getProtocol())
                && url.getUserInfo() == null && url.getPort() == -1
                && (host.equals("github.com")
                    || host.equals("release-assets.githubusercontent.com")
                    || host.equals("objects.githubusercontent.com"));
        } catch (Exception error) {
            return false;
        }
    }

    static boolean isSafeArchiveSize(long size) {
        return size > 0L && size <= MAX_ARCHIVE_BYTES;
    }

    static boolean isFontFamilyArchive(String name) {
        if (name == null || !name.matches("[A-Za-z0-9][A-Za-z0-9._+-]*\\.zip")) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        // These are a font-patching utility and a glyph-only package, not terminal text families.
        return !lower.equals("fontpatcher.zip") && !lower.equals("nerdfontssymbolsonly.zip");
    }

    private static String formatFamilyName(String family) {
        StringBuilder formatted = new StringBuilder();
        for (int i = 0; i < family.length(); i++) {
            char current = family.charAt(i);
            if (i > 0 && Character.isUpperCase(current)
                && (Character.isLowerCase(family.charAt(i - 1)) || Character.isDigit(family.charAt(i - 1)))) {
                formatted.append(' ');
            }
            formatted.append(current);
        }
        return formatted.toString();
    }

    static void downloadAndInstall(Context context, FontAsset font) throws IOException {
        if (context == null || font == null) throw new IOException("Invalid font selection");

        // Recover only abandoned temporary files from earlier interrupted font operations.
        TermuxTemporaryStorageManager.cleanupStaleFontInstallerFiles(context);
        if (TermuxSecurityPolicy.isAdvancedProtectionEnabled(context)
            && !isAllowedUnderAdvancedProtection(font)) {
            throw new IOException("Android Advanced Protection is enabled; only official SHA-256 verified Nerd Fonts can be installed.");
        }

        File downloaded = new File(context.getCacheDir(),
            "prime-font-" + UUID.randomUUID() + (font.archive ? ".zip" : ".font"));
        File candidate = null;
        try {
            if (font.archive) {
                downloadArchive(font, downloaded);
                candidate = File.createTempFile("prime-nerd-font-", ".tmp", context.getCacheDir());
                extractBestMonoFont(downloaded, candidate);
            } else {
                downloadDirectFont(font, downloaded);
                candidate = downloaded;
            }
            if (!isValidFont(candidate)) throw new IOException("Downloaded font failed OpenType structure validation");
            replaceTerminalFont(candidate);
        } finally {
            if (downloaded.exists()) downloaded.delete();
            if (candidate != null && candidate.exists() && !candidate.equals(downloaded)) candidate.delete();
        }
    }

    static List<FontAsset> loadAdditionalFontCatalog(Context context) throws IOException, JSONException {
        if (context == null) throw new IOException("Application context is unavailable");
        byte[] data;
        try (InputStream input = context.getAssets().open("prime-font-catalog.json")) {
            data = readLimited(input, MAX_FONT_CATALOG_BYTES);
        }

        JSONObject root = new JSONObject(new String(data, "UTF-8"));
        if (root.optInt("manifestVersion", -1) != 1) {
            throw new IOException("Unsupported additional font catalogue version");
        }
        JSONArray fonts = root.optJSONArray("fonts");
        if (fonts == null || fonts.length() > 512) {
            throw new IOException("Additional font catalogue is invalid or exceeds its entry limit");
        }

        String googleFontsCommit = root.optString("googleFontsCommit", "");
        JSONArray developerSources = root.optJSONArray("developerFontSources");
        if (!isGitCommit(googleFontsCommit) || developerSources == null) {
            throw new IOException("Pinned font source manifest is incomplete");
        }

        List<FontAsset> result = new ArrayList<>();
        Set<String> uniqueEntries = new HashSet<>();
        for (int i = 0; i < fonts.length(); i++) {
            JSONObject item = fonts.optJSONObject(i);
            if (item == null) continue;
            String source = item.optString("source", "");
            String name = item.optString("name", "");
            String filename = item.optString("filename", "");
            String url = item.optString("url", "");
            long size = item.optLong("size", 0L);
            String checksum = item.optString("checksum", "");
            String checksumType = item.optString("checksumType", "");
            if (!(source.equals("Google Fonts") || source.equals("Developer Fonts"))
                || name.trim().isEmpty() || !isSafeFontFilename(filename)
                || size < 12L || size > MAX_FONT_BYTES
                || !checksum.matches("(?i)[0-9a-f]{40}")
                || !checksumType.equals("git-blob-sha1")
                || !isTrustedCatalogFontUrl(url, source, googleFontsCommit, developerSources)) continue;

            String key = source + ":" + filename.toLowerCase(Locale.ROOT);
            if (!uniqueEntries.add(key)) continue;
            result.add(new FontAsset(name, name, source, filename, url, size, checksum, checksumType, false));
        }
        if (result.isEmpty()) throw new IOException("No verified additional fonts were found in the pinned catalogue");
        return result;
    }

    static boolean isGitCommit(String value) {
        return value != null && value.matches("(?i)[0-9a-f]{40}");
    }

    static boolean isSafeFontFilename(String filename) {
        return filename != null
            && filename.matches("[A-Za-z0-9][A-Za-z0-9_ .()\\[\\]+-]*\\.(?i:ttf|otf)")
            && !filename.contains("..") && !filename.contains("/") && !filename.contains("\\\\");
    }

    static boolean isTrustedRawFontUrl(String value) {
        if (value == null || !value.startsWith(RAW_GITHUB_PREFIX)) return false;
        try {
            URL url = new URL(value);
            String path = url.getPath();
            return "https".equalsIgnoreCase(url.getProtocol())
                && "raw.githubusercontent.com".equalsIgnoreCase(url.getHost())
                && url.getUserInfo() == null && url.getPort() == -1
                && url.getQuery() == null && url.getRef() == null
                && path.matches("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/[A-Fa-f0-9]{40}/.+\\.(?i:ttf|otf)")
                && !path.contains("/../") && !path.contains("/./") && !path.contains("\\\\");
        } catch (Exception error) {
            return false;
        }
    }

    private static boolean isTrustedCatalogFontUrl(String value, String source,
                                                    String googleFontsCommit, JSONArray developerSources) {
        if (!isTrustedRawFontUrl(value)) return false;
        try {
            URL url = new URL(value);
            String[] parts = url.getPath().split("/", 6);
            if (parts.length < 6) return false;
            String repository = parts[1] + "/" + parts[2];
            String commit = parts[3];

            String[] pinnedRepositories = new String[developerSources.length()];
            String[] pinnedCommits = new String[developerSources.length()];
            for (int i = 0; i < developerSources.length(); i++) {
                JSONObject item = developerSources.optJSONObject(i);
                if (item == null) continue;
                pinnedRepositories[i] = item.optString("repository", "");
                pinnedCommits[i] = item.optString("commit", "");
            }

            return isTrustedFontSourceCommit(source, repository, commit,
                googleFontsCommit, pinnedRepositories, pinnedCommits);
        } catch (Exception error) {
            return false;
        }
    }

    static boolean isTrustedFontSourceCommit(String source, String repository, String commit,
                                             String googleFontsCommit, String[] developerRepositories,
                                             String[] developerCommits) {
        if (!isGitCommit(commit) || repository == null) return false;
        if ("Google Fonts".equals(source)) {
            return "google/fonts".equalsIgnoreCase(repository)
                && isGitCommit(googleFontsCommit)
                && googleFontsCommit.equalsIgnoreCase(commit);
        }
        if (!"Developer Fonts".equals(source) || developerRepositories == null || developerCommits == null
            || developerRepositories.length != developerCommits.length) return false;

        for (int i = 0; i < developerRepositories.length; i++) {
            if (repository.equalsIgnoreCase(developerRepositories[i])
                && commit.equalsIgnoreCase(developerCommits[i])) return true;
        }
        return false;
    }

    static boolean isTrustedFontSourceCommitForTest(String source, String repository, String commit,
                                                    String googleFontsCommit, String[] developerRepositories,
                                                    String[] developerCommits) {
        return isTrustedFontSourceCommit(source, repository, commit, googleFontsCommit,
            developerRepositories, developerCommits);
    }

    static boolean isAllowedUnderAdvancedProtection(FontAsset font) {
        return font != null && font.archive && "Nerd Fonts".equals(font.source)
            && "sha256".equalsIgnoreCase(font.checksumType)
            && font.checksum != null && font.checksum.matches("(?i)[0-9a-f]{64}")
            && isSafeArchiveSize(font.size)
            && isTrustedNerdFontArchiveUrl(font.downloadUrl);
    }

    private static void downloadDirectFont(FontAsset font, File destination) throws IOException {
        if (!isTrustedRawFontUrl(font.downloadUrl)) throw new IOException("Untrusted font source URL");
        HttpURLConnection connection = openConnection(new URL(font.downloadUrl));
        try {
            int response = connection.getResponseCode();
            if (response < 200 || response >= 300) {
                throw new IOException("Font download failed: HTTP " + response);
            }
            URL finalUrl = connection.getURL();
            if (!"https".equalsIgnoreCase(finalUrl.getProtocol())
                || !"raw.githubusercontent.com".equalsIgnoreCase(finalUrl.getHost())
                || !isTrustedRawFontUrl(finalUrl.toString())) {
                throw new IOException("Font download redirected to an untrusted host");
            }
            long contentLength = connection.getContentLength();
            if (contentLength > 0L && contentLength != font.size) {
                throw new IOException("Font file size does not match its pinned source revision");
            }
            MessageDigest gitSha1 = newGitBlobDigest(font.size);
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(destination)) {
                copyLimited(input, output, MAX_FONT_BYTES, gitSha1);
                output.getFD().sync();
            }
            if (!toHex(gitSha1.digest()).equals(font.checksum)) {
                destination.delete();
                throw new IOException("Font failed pinned Git source integrity verification");
            }
            if (!isValidFont(destination)) throw new IOException("Downloaded file is not a supported TTF/OTF font");
        } finally {
            connection.disconnect();
        }
    }

    private static MessageDigest newGitBlobDigest(long size) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(("blob " + size + "\0").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return digest;
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("Git SHA-1 verification is unavailable", error);
        }
    }

    private static void downloadArchive(FontAsset font, File destination) throws IOException {
        URL url = new URL(font.downloadUrl);
        if (!isTrustedNerdFontArchiveUrl(font.downloadUrl)) {
            throw new IOException("Untrusted font download URL");
        }

        HttpURLConnection connection = openConnection(url);
        try {
            int response = connection.getResponseCode();
            if (response < 200 || response >= 300) {
                throw new IOException("Font download failed: HTTP " + response);
            }

            URL finalUrl = connection.getURL();
            if (!isTrustedNerdFontArchiveRedirectUrl(finalUrl.toString())) {
                throw new IOException("Font download redirected to an untrusted host");
            }

            long contentLength = connection.getContentLength();
            if (contentLength > MAX_ARCHIVE_BYTES) {
                throw new IOException("Font archive exceeds the safe download limit");
            }
            if (contentLength > 0L && contentLength != font.size) {
                throw new IOException("Font archive size does not match the release catalogue");
            }

            MessageDigest sha256 = newSha256();
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(destination)) {
                copyLimited(input, output, MAX_ARCHIVE_BYTES, sha256);
                output.getFD().sync();
            }

            String actualDigest = toHex(sha256.digest());
            if (!actualDigest.equals(font.checksum)) {
                if (destination.exists()) destination.delete();
                throw new IOException("Font archive failed SHA-256 verification");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection openConnection(URL url) throws IOException {
        return openConnection(url, 20000, 60000);
    }

    private static HttpURLConnection openConnection(URL url, int connectTimeoutMs,
                                                     int readTimeoutMs) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setUseCaches(false);
        connection.setConnectTimeout(connectTimeoutMs);
        connection.setReadTimeout(readTimeoutMs);
        connection.setRequestProperty("User-Agent", "Termux-Font-Installer/1.0");
        connection.setRequestProperty("Accept-Encoding", "identity");
        return connection;
    }

    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            int total = 0;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > limit) throw new IOException("Nerd Fonts response is too large");
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static void copyLimited(InputStream input, FileOutputStream output, long limit,
                                    MessageDigest digest) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > limit) throw new IOException("Download exceeds the safe file size limit");
            digest.update(buffer, 0, read);
            output.write(buffer, 0, read);
        }
    }

    private static MessageDigest newSha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable on this Android runtime", error);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        }
        return result.toString();
    }

    private static void extractBestMonoFont(File archive, File candidate) throws IOException {
        int bestRank = Integer.MAX_VALUE;
        int entryCount = 0;
        long totalUncompressed = 0L;
        byte[] buffer = new byte[8192];
        File staged = File.createTempFile("prime-font-stage-", ".tmp", candidate.getParentFile());

        try {
            try (FileInputStream fileInput = new FileInputStream(archive);
                 ZipInputStream zip = new ZipInputStream(fileInput)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entryCount > MAX_ARCHIVE_ENTRIES) {
                        throw new IOException("Font archive contains too many entries");
                    }
                    if (entry.isDirectory()) {
                        zip.closeEntry();
                        continue;
                    }

                    int rank = fontPriority(entry.getName());
                    boolean candidateEntry = rank < bestRank;
                    FileOutputStream output = candidateEntry ? new FileOutputStream(staged, false) : null;
                    long entryBytes = 0L;
                    boolean tooLarge = false;
                    try {
                        int read;
                        while ((read = zip.read(buffer)) != -1) {
                            totalUncompressed += read;
                            if (totalUncompressed > MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                                throw new IOException("Font archive expands beyond the safe extraction limit");
                            }
                            if (output != null && !tooLarge) {
                                entryBytes += read;
                                if (entryBytes > MAX_FONT_BYTES) {
                                    tooLarge = true;
                                } else {
                                    output.write(buffer, 0, read);
                                }
                            }
                        }
                        if (output != null) output.getFD().sync();
                    } finally {
                        if (output != null) output.close();
                    }
                    zip.closeEntry();

                    if (candidateEntry) {
                        if (!tooLarge && isValidFont(staged)) {
                            if (candidate.exists() && !candidate.delete()) {
                                throw new IOException("Unable to replace the extracted font candidate");
                            }
                            if (!staged.renameTo(candidate)) {
                                throw new IOException("Unable to stage the selected font file");
                            }
                            bestRank = rank;
                        } else if (staged.exists() && !staged.delete()) {
                            throw new IOException("Unable to discard an invalid extracted font");
                        }
                    }
                }
            }
        } finally {
            if (staged.exists()) staged.delete();
        }

        if (bestRank == Integer.MAX_VALUE || !candidate.isFile() || candidate.length() == 0L) {
            throw new IOException("No compatible Nerd Font Mono regular font was found in the archive");
        }
    }

    static int fontPriority(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (!(lower.endsWith(".ttf") || lower.endsWith(".otf"))) return Integer.MAX_VALUE;

        String fileName = lower.substring(lower.lastIndexOf('/') + 1);
        if (fileName.contains("nerdfontmono-regular.")) return 0;
        // A bold/italic Mono face is still fixed-width; a proportional Nerd Font is not.
        if (fileName.contains("nerdfontmono-")) return 1;
        return Integer.MAX_VALUE;
    }

    static boolean isValidFont(File file) throws IOException {
        if (file == null || !file.isFile() || file.length() < 12L || file.length() > MAX_FONT_BYTES) return false;

        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long fileLength = input.length();
            int signature = input.readInt();
            if (signature != 0x00010000 && signature != 0x4f54544f
                && signature != 0x74727565 && signature != 0x74797031) return false;

            int tableCount = input.readUnsignedShort();
            input.skipBytes(6);
            if (tableCount < 6 || tableCount > MAX_SFNT_TABLES) return false;
            long directoryEnd = 12L + tableCount * 16L;
            if (directoryEnd > fileLength) return false;

            Map<String, long[]> tables = new HashMap<>();
            for (int i = 0; i < tableCount; i++) {
                byte[] tagBytes = new byte[4];
                input.readFully(tagBytes);
                String tag = new String(tagBytes, java.nio.charset.StandardCharsets.US_ASCII);
                input.readInt();
                long offset = readUnsignedInt(input);
                long length = readUnsignedInt(input);
                if (length > fileLength || offset > fileLength || length > fileLength - offset) return false;
                if (length > 0L && offset < directoryEnd) return false;
                if (tables.put(tag, new long[] {offset, length}) != null) return false;
            }

            long[] head = tables.get("head");
            long[] hhea = tables.get("hhea");
            long[] maxp = tables.get("maxp");
            long[] hmtx = tables.get("hmtx");
            long[] cmap = tables.get("cmap");
            long[] name = tables.get("name");
            long[] post = tables.get("post");
            long[] os2 = tables.get("OS/2");

            if (!hasMinimumLength(head, 54L) || !hasMinimumLength(hhea, 36L)
                || !hasMinimumLength(maxp, 6L) || !hasMinimumLength(hmtx, 4L)
                || !hasMinimumLength(cmap, 4L) || !hasMinimumLength(name, 6L)
                || !hasMinimumLength(post, 16L) || !hasMinimumLength(os2, 10L)) return false;

            input.seek(maxp[0] + 4L);
            int glyphCount = input.readUnsignedShort();
            input.seek(hhea[0] + 34L);
            int horizontalMetrics = input.readUnsignedShort();
            if (glyphCount == 0 || horizontalMetrics == 0 || horizontalMetrics > glyphCount) return false;
            long requiredHmtxLength = (long) horizontalMetrics * 4L
                + (long) (glyphCount - horizontalMetrics) * 2L;
            if (hmtx[1] < requiredHmtxLength) return false;

            input.seek(cmap[0]);
            if (input.readUnsignedShort() != 0) return false;
            int cmapCount = input.readUnsignedShort();
            if (cmapCount == 0 || cmapCount > 128 || 4L + cmapCount * 8L > cmap[1]) return false;
            for (int i = 0; i < cmapCount; i++) {
                input.skipBytes(4);
                long subtableOffset = input.readInt() & 0xffffffffL;
                if (subtableOffset < 4L + cmapCount * 8L || subtableOffset > cmap[1] - 2L) return false;
            }

            input.seek(name[0]);
            int nameVersion = input.readUnsignedShort();
            int nameCount = input.readUnsignedShort();
            int stringOffset = input.readUnsignedShort();
            if ((nameVersion != 0 && nameVersion != 1)
                || 6L + (long) nameCount * 12L > name[1]
                || stringOffset > name[1]) return false;
            for (int i = 0; i < nameCount; i++) {
                input.skipBytes(8);
                int stringLength = input.readUnsignedShort();
                int stringPosition = input.readUnsignedShort();
                if ((long) stringOffset + stringPosition + stringLength > name[1]) return false;
            }

            long[] glyf = tables.get("glyf");
            long[] loca = tables.get("loca");
            long[] cff = tables.get("CFF ");
            long[] cff2 = tables.get("CFF2");
            if (glyf != null) {
                if (loca == null) return false;
                input.seek(head[0] + 50L);
                int locaFormat = input.readShort();
                if (locaFormat != 0 && locaFormat != 1) return false;
                long locaEntryBytes = locaFormat == 0 ? 2L : 4L;
                long requiredLocaLength = ((long) glyphCount + 1L) * locaEntryBytes;
                if (loca[1] < requiredLocaLength) return false;

                long previousOffset = -1L;
                for (int i = 0; i <= glyphCount; i++) {
                    input.seek(loca[0] + i * locaEntryBytes);
                    long glyphOffset = locaFormat == 0
                        ? (long) input.readUnsignedShort() * 2L
                        : readUnsignedInt(input);
                    if (glyphOffset < previousOffset || glyphOffset > glyf[1]) return false;
                    previousOffset = glyphOffset;
                }
            } else if ((cff == null || cff[1] == 0L) && (cff2 == null || cff2[1] == 0L)) {
                return false;
            }

            return true;
        } catch (EOFException | IndexOutOfBoundsException error) {
            return false;
        }
    }

    private static boolean hasMinimumLength(long[] table, long minimumLength) {
        return table != null && table[1] >= minimumLength;
    }

    private static long readUnsignedInt(RandomAccessFile input) throws IOException {
        return input.readInt() & 0xffffffffL;
    }

    private static void replaceTerminalFont(File source) throws IOException {
        File destination = TermuxConstants.TERMUX_FONT_FILE;
        File parent = destination.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IOException("Unable to create Termux font directory");
        }

        File pending = File.createTempFile(".prime-font-", ".tmp", parent);
        File backup = new File(parent, ".font.ttf.prime-backup");
        boolean hadOriginal = destination.isFile();
        try {
            try (FileInputStream input = new FileInputStream(source);
                 FileOutputStream output = new FileOutputStream(pending)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                output.getFD().sync();
            }

            if (!isValidFont(pending)) throw new IOException("Downloaded font did not pass file validation");
            if (backup.exists() && !backup.delete()) throw new IOException("Unable to clear the previous font backup");
            if (hadOriginal && !destination.renameTo(backup)) {
                throw new IOException("Unable to preserve the currently installed font");
            }
            if (!pending.renameTo(destination)) {
                if (hadOriginal) backup.renameTo(destination);
                throw new IOException("Unable to activate the selected font");
            }
            if (backup.exists()) backup.delete();
        } finally {
            if (pending.exists()) pending.delete();
        }
    }

}
