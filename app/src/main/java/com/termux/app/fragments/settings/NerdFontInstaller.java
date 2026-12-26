package com.termux.app.fragments.settings;

import android.content.Context;

import com.termux.shared.termux.TermuxConstants;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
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
    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final long MAX_ARCHIVE_BYTES = 100L * 1024L * 1024L;
    private static final long MAX_FONT_BYTES = 64L * 1024L * 1024L;

    private NerdFontInstaller() { }

    static final class FontAsset {
        final String name;
        final String displayName;
        final String downloadUrl;
        final long size;
        final String sha256;

        FontAsset(String name, String displayName, String downloadUrl, long size, String digest) {
            this.name = name;
            this.displayName = displayName;
            this.downloadUrl = downloadUrl;
            this.size = size;
            this.sha256 = digest.substring("sha256:".length()).toLowerCase(Locale.ROOT);
        }
    }

    static List<FontAsset> fetchLatestFonts() throws IOException, JSONException {
        HttpURLConnection connection = openConnection(new URL(RELEASE_API));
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
                    || !url.startsWith(RELEASE_DOWNLOAD_PREFIX)
                    || size <= 0L || size > MAX_ARCHIVE_BYTES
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

        File archive = new File(context.getCacheDir(), "nerd-font-" + UUID.randomUUID() + ".zip");
        File candidate = null;
        try {
            downloadArchive(font, archive);
            candidate = File.createTempFile("prime-nerd-font-", ".tmp", context.getCacheDir());
            extractBestMonoFont(archive, candidate);
            replaceTerminalFont(candidate);

        } finally {
            if (archive.exists()) archive.delete();
            if (candidate != null && candidate.exists()) candidate.delete();
        }
    }

    private static void downloadArchive(FontAsset font, File destination) throws IOException {
        URL url = new URL(font.downloadUrl);
        if (!"https".equalsIgnoreCase(url.getProtocol())
            || !"github.com".equalsIgnoreCase(url.getHost())
            || !url.getPath().startsWith("/ryanoasis/nerd-fonts/releases/download/")) {
            throw new IOException("Untrusted font download URL");
        }

        HttpURLConnection connection = openConnection(url);
        try {
            int response = connection.getResponseCode();
            if (response < 200 || response >= 300) {
                throw new IOException("Font download failed: HTTP " + response);
            }

            URL finalUrl = connection.getURL();
            String finalHost = finalUrl.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(finalUrl.getProtocol())
                || !(finalHost.equals("github.com") || finalHost.endsWith(".githubusercontent.com"))) {
                throw new IOException("Font download redirected to an untrusted host");
            }

            long contentLength = connection.getContentLengthLong();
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
            if (!actualDigest.equals(font.sha256)) {
                if (destination.exists()) destination.delete();
                throw new IOException("Font archive failed SHA-256 verification");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection openConnection(URL url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(60000);
        connection.setRequestProperty("User-Agent", "Termux-Prime-Nerd-Font-Installer");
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
            if (total > limit) throw new IOException("Font archive exceeds the safe download limit");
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
        byte[] buffer = new byte[8192];
        File staged = File.createTempFile("prime-font-stage-", ".tmp", candidate.getParentFile());

        try {
            try (FileInputStream fileInput = new FileInputStream(archive);
                 ZipInputStream zip = new ZipInputStream(fileInput)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        zip.closeEntry();
                        continue;
                    }

                    int rank = fontPriority(entry.getName());
                    if (rank < bestRank) {
                        long total = 0;
                        boolean tooLarge = false;
                        try (FileOutputStream output = new FileOutputStream(staged, false)) {
                            int read;
                            while ((read = zip.read(buffer)) != -1) {
                                total += read;
                                if (total > MAX_FONT_BYTES) {
                                    tooLarge = true;
                                    break;
                                }
                                output.write(buffer, 0, read);
                            }
                            output.getFD().sync();
                        }
                        zip.closeEntry();

                        // Keep the previous best candidate until the higher-priority entry
                        // has passed both the size bound and the font-signature check.
                        if (!tooLarge && isValidFont(staged)) {
                            if (candidate.exists() && !candidate.delete()) {
                                throw new IOException("Unable to replace the extracted font candidate");
                            }
                            if (!staged.renameTo(candidate)) {
                                throw new IOException("Unable to stage the selected font file");
                            }
                            bestRank = rank;
                        } else {
                            staged.delete();
                        }
                    } else {
                        zip.closeEntry();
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
        byte[] header = new byte[4];
        try (FileInputStream input = new FileInputStream(file)) {
            if (input.read(header) != 4) return false;
        }
        String magic = String.format(Locale.ROOT, "%02x%02x%02x%02x",
            header[0] & 0xff, header[1] & 0xff, header[2] & 0xff, header[3] & 0xff);
        return "00010000".equals(magic) || "4f54544f".equals(magic)
            || "74727565".equals(magic) || "74797031".equals(magic);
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
