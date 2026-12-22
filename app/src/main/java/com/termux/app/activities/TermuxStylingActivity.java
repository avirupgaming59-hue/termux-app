package com.termux.app.activities;

import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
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
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app styling manager. Theme catalog and artwork are fetched from the official
 * termux/termux-styling repository; user imports are copied into Termux's private
 * ~/.termux directory using atomic writes.
 */
public final class TermuxStylingActivity extends AppCompatActivity {

    private static final String REPOSITORY = "termux/termux-styling";
    private static final String COLOR_CATALOG =
        "https://api.github.com/repos/" + REPOSITORY + "/contents/app/src/main/assets/colors?ref=master";
    private static final String FONT_CATALOG =
        "https://api.github.com/repos/" + REPOSITORY + "/contents/app/src/main/assets/fonts?ref=master";

    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final int MAX_COLOR_BYTES = 128 * 1024;
    private static final int MAX_FONT_BYTES = 20 * 1024 * 1024;
    private static final int MAX_BACKGROUND_BYTES = 40 * 1024 * 1024;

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
        File home = new File(getFilesDir(), "home");
        File config = new File(home, ".termux");
        if (!config.isDirectory() && !config.mkdirs()) {
            throw new IOException("Cannot create Termux configuration directory");
        }
        return config.getCanonicalFile();
    }

    private void setStatus(String message) {
        runOnUiThread(() -> statusView.setText(message));
    }

    private void showMessage(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private void downloadColorCatalog() {
        downloadCatalog(COLOR_CATALOG, ".properties", true);
    }

    private void downloadFontCatalog() {
        downloadCatalog(FONT_CATALOG, ".ttf", false);
    }

    private void downloadCatalog(String catalogUrl, String extension, boolean colors) {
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
                    if (name.endsWith(extension) && downloadUrl.startsWith(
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

    private byte[] fetchUrl(String address, int limit) throws IOException {
        URL url = new URL(address);
        String host = url.getHost();
        if (!"api.github.com".equals(host) && !"raw.githubusercontent.com".equals(host)) {
            throw new IOException("Blocked theme download host");
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "Termux-InApp-Styling");
        try {
            int response = connection.getResponseCode();
            if (response != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub returned HTTP " + response);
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
        Properties properties = new Properties();
        try (ByteArrayInputStream input = new ByteArrayInputStream(data)) {
            properties.load(input);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid color properties file", exception);
        }
        if (!isColor(properties.getProperty("background")) ||
            !isColor(properties.getProperty("foreground"))) {
            throw new IOException("Theme must contain valid background and foreground colors");
        }
        for (String key : properties.stringPropertyNames()) {
            if (!("background".equals(key) || "foreground".equals(key) || "cursor".equals(key) ||
                key.matches("color([0-9]|1[0-5])"))) {
                throw new IOException("Unsupported theme property: " + key);
            }
            if (!isColor(properties.getProperty(key))) {
                throw new IOException("Invalid color value for " + key);
            }
        }
    }

    private boolean isColor(String value) {
        return value != null && value.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?");
    }

    private void validateFont(byte[] data) throws IOException {
        if (data.length < 12) throw new IOException("Font file is too small");
        String signature = new String(data, 0, 4, StandardCharsets.US_ASCII);
        boolean valid = signature.equals("OTTO") || signature.equals("true") ||
            signature.equals("typ1") || (data[0] == 0 && data[1] == 1 &&
                data[2] == 0 && data[3] == 0);
        if (!valid) throw new IOException("Selected file is not a supported TrueType/OpenType font");
    }

    private void validateImage(byte[] data) throws IOException {
        if (data.length < 16) throw new IOException("Image file is too small");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0 ||
            options.outWidth > 30000 || options.outHeight > 30000) {
            throw new IOException("Unsupported or invalid image file");
        }
    }

    private void atomicWrite(File destination, byte[] data) throws IOException {
        AtomicFile atomicFile = new AtomicFile(destination);
        FileOutputStream output = null;
        try {
            output = atomicFile.startWrite();
            output.write(data);
            output.flush();
            atomicFile.finishWrite(output);
        } catch (IOException | RuntimeException exception) {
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
