package com.termux.app.activities;

import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.TermuxActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app styling manager. Theme catalog assets are fetched from the user's
 * termux-styling fork over HTTPS; validated imports are copied into Termux's
 * private ~/.termux directory using symlink checks and atomic writes.
 */
public final class TermuxStylingActivity extends AppCompatActivity {

    private static final String REPOSITORY = "avirupgaming59-hue/termux-styling";
    // Raw static catalogs avoid GitHub's unauthenticated REST API rate limit.
    private static final String COLOR_CATALOG =
        "https://raw.githubusercontent.com/" + REPOSITORY + "/master/catalogs/colors.json";
    private static final String FONT_CATALOG =
        "https://raw.githubusercontent.com/" + REPOSITORY + "/master/catalogs/fonts.json";

    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final int MAX_COLOR_BYTES = 128 * 1024;
    private static final int MAX_FONT_BYTES = 20 * 1024 * 1024;
    private static final int MAX_BACKGROUND_BYTES = 40 * 1024 * 1024;
    private static final long MAX_BACKGROUND_PIXELS = 16_000_000L;

    private static final ExecutorService NETWORK_EXECUTOR = Executors.newSingleThreadExecutor();

    private ActivityResultLauncher<String> colorFilePicker;
    private ActivityResultLauncher<String> fontFilePicker;
    private ActivityResultLauncher<String> backgroundPicker;
    private TextView statusView;

    private static final class ThemeItem {
        final String name;
        final String downloadUrl;

        ThemeItem(String name, String downloadUrl) {
            this.name = name;
            this.downloadUrl = downloadUrl;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.termux_styling_title);

        colorFilePicker = registerForActivityResult(new ActivityResultContracts.GetContent(),
            uri -> importSelectedFile(uri, "color"));
        fontFilePicker = registerForActivityResult(new ActivityResultContracts.GetContent(),
            uri -> importSelectedFile(uri, "font"));
        backgroundPicker = registerForActivityResult(new ActivityResultContracts.GetContent(),
            uri -> importSelectedFile(uri, "background"));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(18);
        content.setPadding(padding, padding, padding, padding);

        TextView description = new TextView(this);
        description.setText(R.string.termux_styling_description);
        description.setTextSize(14);
        content.addView(description, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusView = new TextView(this);
        statusView.setText(R.string.termux_styling_ready);
        statusView.setTextSize(12);
        statusView.setPadding(0, dp(12), 0, dp(8));
        content.addView(statusView);

        addButton(content, R.string.termux_styling_download_colors, this::downloadColorCatalog);
        addButton(content, R.string.termux_styling_download_fonts, this::downloadFontCatalog);
        addButton(content, R.string.termux_styling_import_colors, () -> colorFilePicker.launch("*/*"));
        addButton(content, R.string.termux_styling_import_font, () -> fontFilePicker.launch("*/*"));
        addButton(content, R.string.termux_styling_change_background, () -> backgroundPicker.launch("image/*"));
        addButton(content, R.string.termux_styling_reset_background, this::resetBackground);
        addButton(content, R.string.termux_styling_reset_style, this::resetStyle);

        TextView source = new TextView(this);
        source.setText(R.string.termux_styling_source_notice);
        source.setTextSize(12);
        source.setPadding(0, dp(18), 0, 0);
        content.addView(source);

        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(content);
        setContentView(scrollView);
    }

    private void addButton(LinearLayout parent, int label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(6);
        parent.addView(button, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private File termuxConfigDirectory() throws IOException {
        File filesRoot = getFilesDir().getCanonicalFile();
        File home = new File(filesRoot, "home");
        ensurePrivateDirectory(home, new File(filesRoot, "home"));
        File config = new File(home, ".termux");
        ensurePrivateDirectory(config, new File(home, ".termux"));
        return config;
    }

    private void ensurePrivateDirectory(File directory, File expectedPath) throws IOException {
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Cannot create Termux configuration directory");
        }
        final StructStat stat;
        try {
            stat = Os.lstat(directory.getAbsolutePath());
        } catch (ErrnoException exception) {
            throw new IOException("Cannot inspect Termux configuration directory", exception);
        }
        if (OsConstants.S_ISLNK(stat.st_mode) || !OsConstants.S_ISDIR(stat.st_mode) ||
            stat.st_uid != Process.myUid() ||
            !directory.getCanonicalFile().equals(expectedPath.getAbsoluteFile())) {
            throw new IOException("Unsafe Termux configuration directory");
        }
    }

    private void assertSafeDestination(File destination) throws IOException {
        File config = termuxConfigDirectory();
        if (!destination.getParentFile().getCanonicalFile().equals(config.getCanonicalFile())) {
            throw new IOException("Styling destination escaped the private Termux directory");
        }
        String[] names = new String[]{destination.getName(), destination.getName() + ".new",
            destination.getName() + ".bak"};
        for (String name : names) {
            File candidate = new File(config, name);
            final StructStat stat;
            try {
                stat = Os.lstat(candidate.getAbsolutePath());
            } catch (ErrnoException exception) {
                if (exception.errno == OsConstants.ENOENT) continue;
                throw new IOException("Cannot inspect styling destination", exception);
            }
            if (OsConstants.S_ISLNK(stat.st_mode) || !OsConstants.S_ISREG(stat.st_mode) ||
                stat.st_uid != Process.myUid()) {
                throw new IOException("Unsafe existing styling file: " + name);
            }
        }
    }

    private void setStatus(String message) {
        runOnUiThread(() -> statusView.setText(message));
    }

    private void showMessage(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private void downloadColorCatalog() {
        downloadCatalog(COLOR_CATALOG, new String[]{".properties"}, true);
    }

    private void downloadFontCatalog() {
        downloadCatalog(FONT_CATALOG, new String[]{".ttf", ".otf"}, false);
    }

    private void downloadCatalog(String catalogUrl, String[] extensions, boolean colors) {
        setStatus(getString(R.string.termux_styling_loading_catalog));
        NETWORK_EXECUTOR.execute(() -> {
            try {
                String json = new String(fetchUrl(catalogUrl, MAX_CATALOG_BYTES), StandardCharsets.UTF_8);
                JSONArray files = new JSONArray(json);
                List<ThemeItem> items = new ArrayList<>();
                for (int i = 0; i < files.length(); i++) {
                    JSONObject item = files.getJSONObject(i);
                    String name = item.optString("name", "");
                    String downloadUrl = item.optString("download_url", "");
                    if (hasExtension(name, extensions) && downloadUrl.startsWith(
                        "https://raw.githubusercontent.com/" + REPOSITORY + "/")) {
                        items.add(new ThemeItem(name, downloadUrl));
                    }
                }
                if (items.isEmpty()) throw new IOException("No compatible files found in the theme catalog");
                runOnUiThread(() -> showCatalog(items, colors));
            } catch (Exception exception) {
                setStatus(getString(R.string.termux_styling_catalog_failed));
                showMessage(getString(R.string.termux_styling_download_failed) + exception.getMessage());
            }
        });
    }

    private boolean hasExtension(String name, String[] extensions) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String extension : extensions) {
            if (lower.endsWith(extension)) return true;
        }
        return false;
    }

    private void showCatalog(List<ThemeItem> items, boolean colors) {
        String[] names = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            names[i] = displayName(items.get(i).name);
        }
        new android.app.AlertDialog.Builder(this)
            .setTitle(colors ? R.string.termux_styling_choose_colors : R.string.termux_styling_choose_font)
            .setItems(names, (dialog, which) -> downloadAndApply(items.get(which), colors))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private String displayName(String filename) {
        int dot = filename.lastIndexOf('.');
        String name = dot > 0 ? filename.substring(0, dot) : filename;
        return name.replace('-', ' ').replace('_', ' ');
    }

    private void downloadAndApply(ThemeItem item, boolean colors) {
        setStatus(getString(R.string.termux_styling_downloading) + item.name);
        NETWORK_EXECUTOR.execute(() -> {
            try {
                byte[] data = fetchUrl(item.downloadUrl, colors ? MAX_COLOR_BYTES : MAX_FONT_BYTES);
                if (colors) {
                    validateColors(data);
                    atomicWrite(new File(termuxConfigDirectory(), "colors.properties"), data);
                } else {
                    validateFont(data);
                    atomicWrite(new File(termuxConfigDirectory(), "font.ttf"), data);
                }
                runOnUiThread(() -> {
                    setStatus(getString(R.string.termux_styling_applied) + item.name);
                    TermuxActivity.updateTermuxActivityStyling(getApplicationContext(), true);
                    showMessage(getString(R.string.termux_styling_applied) + item.name);
                });
            } catch (Exception exception) {
                setStatus(getString(R.string.termux_styling_apply_failed));
                showMessage(getString(R.string.termux_styling_download_failed) + exception.getMessage());
            }
        });
    }

    private boolean isAllowedDownloadHost(String host) {
        return "api.github.com".equals(host) ||
            "raw.githubusercontent.com".equals(host) ||
            "githubusercontent.com".equals(host) ||
            host.endsWith(".githubusercontent.com");
    }

    private byte[] fetchUrl(String address, int limit) throws IOException {
        URL url = new URL(address);
        for (int redirectCount = 0; redirectCount <= 3; redirectCount++) {
            if (!"https".equalsIgnoreCase(url.getProtocol()) ||
                !isAllowedDownloadHost(url.getHost())) {
                throw new IOException("Blocked theme download URL");
            }

            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(25000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "Termux-InApp-Styling");
            connection.setRequestProperty("Accept",
                "api.github.com".equals(url.getHost()) ? "application/vnd.github+json" : "*/*");
            try {
                int response = connection.getResponseCode();
                if (response == HttpURLConnection.HTTP_MOVED_PERM ||
                    response == HttpURLConnection.HTTP_MOVED_TEMP ||
                    response == HttpURLConnection.HTTP_SEE_OTHER ||
                    response == 307 || response == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || redirectCount == 3) {
                        throw new IOException("Theme download redirect is invalid or excessive");
                    }
                    URL redirected = new URL(url, location);
                    if (!"https".equalsIgnoreCase(redirected.getProtocol()) ||
                        !isAllowedDownloadHost(redirected.getHost())) {
                        throw new IOException("Blocked theme download redirect");
                    }
                    url = redirected;
                    continue;
                }
                if (response != HttpURLConnection.HTTP_OK) {
                    throw new IOException("Theme server returned HTTP " + response);
                }
                int length = connection.getContentLength();
                if (length > limit) throw new IOException("Downloaded file exceeds the size limit");
                try (InputStream input = connection.getInputStream()) {
                    return readLimited(input, limit);
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many theme download redirects");
    }

    private byte[] readLimited(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > limit) throw new IOException("File exceeds the size limit");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private void importSelectedFile(Uri uri, String kind) {
        if (uri == null) return;
        NETWORK_EXECUTOR.execute(() -> {
            try {
                int limit = "color".equals(kind) ? MAX_COLOR_BYTES :
                    ("font".equals(kind) ? MAX_FONT_BYTES : MAX_BACKGROUND_BYTES);
                byte[] data;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Cannot open selected file");
                    data = readLimited(input, limit);
                }

                File config = termuxConfigDirectory();
                if ("color".equals(kind)) {
                    validateColors(data);
                    atomicWrite(new File(config, "colors.properties"), data);
                } else if ("font".equals(kind)) {
                    validateFont(data);
                    atomicWrite(new File(config, "font.ttf"), data);
                } else {
                    validateImage(data);
                    atomicWrite(new File(config, "background"), data);
                }

                runOnUiThread(() -> {
                    setStatus(getString(R.string.termux_styling_applied));
                    TermuxActivity.updateTermuxActivityStyling(getApplicationContext(), true);
                    showMessage(getString(R.string.termux_styling_applied));
                });
            } catch (Exception exception) {
                setStatus(getString(R.string.termux_styling_apply_failed));
                showMessage(getString(R.string.termux_styling_import_failed) + exception.getMessage());
            }
        });
    }

    private void validateColors(byte[] data) throws IOException {
        final int maxBytes = 256 * 1024;
        if (data.length == 0 || data.length > maxBytes) throw new IOException("Theme is empty or exceeds 256 KiB");
        for (byte value : data) if (value == 0) throw new IOException("Theme contains a null byte");

        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(data)).toString();
        } catch (java.nio.charset.CharacterCodingException exception) {
            throw new IOException("Theme must be valid UTF-8", exception);
        }
        if (text.length() > maxBytes || text.matches("(?s).*[\\u202A-\\u202E\\u2066-\\u2069].*")) {
            throw new IOException("Theme contains disallowed formatting characters");
        }

        java.util.Set<String> seen = new java.util.HashSet<>();
        String normalized = text.replace("\r\n", "\n");
        if (normalized.indexOf('\r') >= 0) throw new IOException("Unsupported line ending");
        String[] lines = normalized.split("\n", -1);
        if (lines.length > 1024) throw new IOException("Theme has too many lines");
        java.util.regex.Pattern keyPattern = java.util.regex.Pattern.compile(
            "^(foreground|background|cursor|color(?:[0-9]|[1-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-5]))$");
        java.util.regex.Pattern colorPattern = java.util.regex.Pattern.compile(
            "^(#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})|rgb:(?:[0-9a-fA-F]{2}|[0-9a-fA-F]{4})/(?:[0-9a-fA-F]{2}|[0-9a-fA-F]{4})/(?:[0-9a-fA-F]{2}|[0-9a-fA-F]{4}))$");
        int entries = 0;
        for (int index = 0; index < lines.length; index++) {
            String raw = lines[index];
            if (raw.length() > 256) throw new IOException("Theme line " + (index + 1) + " is too long");
            for (int j = 0; j < raw.length(); j++) {
                char ch = raw.charAt(j);
                if ((ch < 0x20 && ch != '\t') || ch == 0x7f ||
                    (Character.isWhitespace(ch) && ch != ' ' && ch != '\t') ||
                    Character.getType(ch) == Character.FORMAT) {
                    throw new IOException("Theme contains disallowed characters");
                }
            }
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue;
            int equals = line.indexOf('=');
            int colon = line.indexOf(':');
            int separator = equals >= 0 && colon >= 0 ? Math.min(equals, colon) : Math.max(equals, colon);
            if (separator <= 0) throw new IOException("Invalid theme key/value at line " + (index + 1));
            String key = line.substring(0, separator).trim();
            String value = line.substring(separator + 1).trim();
            if (!keyPattern.matcher(key).matches()) throw new IOException("Unsupported theme key: " + key);
            if (!seen.add(key.toLowerCase(java.util.Locale.ROOT))) throw new IOException("Duplicate theme key: " + key);
            if (!colorPattern.matcher(value).matches()) throw new IOException("Invalid color value for " + key);
            entries++;
        }
        if (entries == 0) throw new IOException("Theme contains no color entries");
    }

    private void validateFont(byte[] data) throws IOException {
        final int maximumBytes = 20 * 1024 * 1024;
        final int minimumHeader = 12;
        if (data.length < minimumHeader || data.length > maximumBytes) {
            throw new IOException("Font file is empty or outside the supported 20 MiB limit");
        }

        String signature = new String(data, 0, 4, StandardCharsets.US_ASCII);
        boolean supported = signature.equals("OTTO") || signature.equals("true") ||
            signature.equals("typ1") || (data[0] == 0 && data[1] == 1 && data[2] == 0 && data[3] == 0);
        if (!supported) throw new IOException("Unsupported TrueType/OpenType font header");

        int tableCount = readUInt16(data, 4);
        if (tableCount < 1 || tableCount > 256) throw new IOException("Invalid font table count");
        long directoryEnd = 12L + tableCount * 16L;
        if (directoryEnd > data.length) throw new IOException("Truncated font table directory");

        java.util.Set<String> tags = new java.util.HashSet<>();
        java.util.List<long[]> ranges = new java.util.ArrayList<>();
        long headOffset = -1;
        long[] minimumTables = new long[]{54, 36, 6, 6, 4};
        String[] requiredTags = new String[]{"head", "hhea", "maxp", "name", "cmap"};
        java.util.Map<String, Long> minimumLengths = new java.util.HashMap<>();
        for (int i = 0; i < requiredTags.length; i++) minimumLengths.put(requiredTags[i], minimumTables[i]);

        for (int index = 0; index < tableCount; index++) {
            int base = 12 + index * 16;
            for (int j = 0; j < 4; j++) {
                int value = data[base + j] & 0xff;
                if (value < 0x20 || value > 0x7e) throw new IOException("Invalid font table tag");
            }
            String tag = new String(data, base, 4, StandardCharsets.US_ASCII);
            if (!tags.add(tag)) throw new IOException("Duplicate font table: " + tag);
            long offset = readUInt32(data, base + 8);
            long length = readUInt32(data, base + 12);
            if (length == 0 || offset < directoryEnd || (offset & 3L) != 0 ||
                length > maximumBytes || offset > maximumBytes - length) {
                throw new IOException("Invalid font table range: " + tag);
            }
            Long minimum = minimumLengths.get(tag);
            if (minimum != null && length < minimum) throw new IOException("Font table too short: " + tag);
            if (tag.equals("head")) headOffset = offset;
            long end = offset + length;
            if (end > data.length) throw new IOException("Font data is truncated: " + tag);
            ranges.add(new long[]{offset, end});
        }
        if (headOffset < 0) throw new IOException("Font is missing required tables");
        for (String tag : requiredTags) if (!tags.contains(tag)) throw new IOException("Font is missing " + tag + " table");

        ranges.sort((left, right) -> Long.compare(left[0], right[0]));
        for (int i = 1; i < ranges.size(); i++) {
            if (ranges.get(i - 1)[1] > ranges.get(i)[0]) throw new IOException("Font tables overlap");
        }

        int head = (int) headOffset;
        if (readUInt16(data, head) != 1 || readUInt16(data, head + 2) != 0 ||
            readUInt32(data, head + 12) != 0x5f0f3cf5L) {
            throw new IOException("Invalid font head table signature");
        }
    }

    private int readUInt16(byte[] data, int offset) {
        return ((data[offset] & 0xff) << 8) | (data[offset + 1] & 0xff);
    }

    private long readUInt32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xff) << 24) |
            ((long) (data[offset + 1] & 0xff) << 16) |
            ((long) (data[offset + 2] & 0xff) << 8) |
            (long) (data[offset + 3] & 0xff);
    }

    private void validateImage(byte[] data) throws IOException {
        if (data.length < 16) throw new IOException("Image file is too small");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        long pixelCount = (long) options.outWidth * (long) options.outHeight;
        if (options.outWidth <= 0 || options.outHeight <= 0 ||
            options.outWidth > 30000 || options.outHeight > 30000 ||
            pixelCount > MAX_BACKGROUND_PIXELS) {
            throw new IOException("Unsupported image dimensions or image exceeds the 16-megapixel limit");
        }
    }

    private void atomicWrite(File destination, byte[] data) throws IOException {
        assertSafeDestination(destination);
        AtomicFile atomicFile = new AtomicFile(destination);
        FileOutputStream output = null;
        try {
            output = atomicFile.startWrite();
            StructStat opened = Os.fstat(output.getFD());
            if (!OsConstants.S_ISREG(opened.st_mode) || opened.st_uid != Process.myUid()) {
                atomicFile.failWrite(output);
                output = null;
                throw new IOException("Opened styling file failed ownership/type verification");
            }
            output.write(data);
            output.flush();
            atomicFile.finishWrite(output);
        } catch (IOException | ErrnoException | RuntimeException exception) {
            if (output != null) atomicFile.failWrite(output);
            if (exception instanceof IOException) throw (IOException) exception;
            throw new IOException("Could not save styling file", exception);
        }
    }

    private void resetBackground() {
        try {
            File background = new File(termuxConfigDirectory(), "background");
            if (background.exists() && !background.delete()) {
                throw new IOException("Could not remove the custom background");
            }
            TermuxActivity.updateTermuxActivityStyling(getApplicationContext(), true);
            setStatus(getString(R.string.termux_styling_default_background));
            showMessage(getString(R.string.termux_styling_default_background));
        } catch (Exception exception) {
            showMessage(getString(R.string.termux_styling_apply_failed) + exception.getMessage());
        }
    }

    private void resetStyle() {
        try {
            File config = termuxConfigDirectory();
            File colors = new File(config, "colors.properties");
            File font = new File(config, "font.ttf");
            if (colors.exists() && !colors.delete()) throw new IOException("Could not reset colors");
            if (font.exists() && !font.delete()) throw new IOException("Could not reset font");
            TermuxActivity.updateTermuxActivityStyling(getApplicationContext(), true);
            setStatus(getString(R.string.termux_styling_default_style));
            showMessage(getString(R.string.termux_styling_default_style));
        } catch (Exception exception) {
            showMessage(getString(R.string.termux_styling_apply_failed) + exception.getMessage());
        }
    }
}
