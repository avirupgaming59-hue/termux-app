package com.termux.app.activities;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.storage.TerminalAppearanceManager;
import com.termux.app.storage.TerminalCustomizationManager;
import com.termux.app.storage.TerminalWallpaperController;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

/** GUI for common Termux styling controls; no large shell scripts need to be pasted. */
public class TerminalAppearanceActivity extends AppCompatActivity {
    private static final int REQUEST_FONT = 7401;
    private static final int REQUEST_COLORS = 7402;
    private static final int REQUEST_WALLPAPER = 7403;
    private static final int REQUEST_ASCII = 7404;
    private static final int REQUEST_WALLPAPER_VIDEO = 7405;

    private Spinner theme, cursor, layout, keyStyle, banner;
    private Spinner promptStyle, promptIcon, promptFrame, asciiArt;
    private EditText displayName;
    private CheckBox blink, dashboard;
    private SeekBar fontSize;
    private TextView fontSizeValue;
    private SeekBar wallpaperDim;
    private TextView wallpaperDimValue;
    private Spinner wallpaperMode;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setTitle(R.string.terminal_appearance_title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content);

        TextView intro = new TextView(this);
        intro.setText(R.string.terminal_appearance_notice);
        intro.setTextSize(13);
        content.addView(intro, params());

        theme = addSpinner(content, R.string.terminal_appearance_theme,
            TerminalAppearanceManager.getThemeNames());
        cursor = addSpinner(content, R.string.terminal_appearance_cursor,
            new String[] {"Block", "Bar", "Underline"});
        layout = addSpinner(content, R.string.terminal_appearance_extra_keys,
            new String[] {"Full terminal keys (one row)", "Compact (one row)", "Navigation (one row)"});
        layout.setSelection(0);
        keyStyle = addSpinner(content, R.string.terminal_appearance_key_style,
            new String[] {"Default", "Arrows only", "Arrows all", "All symbols", "None"});
        banner = addSpinner(content, R.string.terminal_appearance_banner,
            new String[] {"Box", "Minimal", "Cyber"});

        promptStyle = addSpinner(content, R.string.terminal_appearance_prompt,
            new String[] {"Classic", "Minimal", "Compact", "Powerline"});
        promptIcon = addSpinner(content, R.string.terminal_appearance_prompt_icon,
            new String[] {"❯", "➜", "λ", "›", "❮", "▶", "$"});
        promptFrame = addSpinner(content, R.string.terminal_appearance_prompt_frame,
            new String[] {"Rounded", "Minimal", "Heavy", "Dots"});
        asciiArt = addSpinner(content, R.string.terminal_appearance_ascii,
            TerminalCustomizationManager.getAsciiNames());

        TextView nameLabel = new TextView(this);
        nameLabel.setText(R.string.terminal_appearance_display_name);
        nameLabel.setPadding(0, dp(12), 0, dp(4));
        content.addView(nameLabel, params());
        displayName = new EditText(this);
        displayName.setSingleLine(true);
        displayName.setHint(R.string.terminal_appearance_display_name_hint);
        content.addView(displayName, params());

        blink = new CheckBox(this);
        blink.setText(R.string.terminal_appearance_cursor_blink);
        blink.setChecked(false);
        content.addView(blink, params());

        dashboard = new CheckBox(this);
        dashboard.setText(R.string.terminal_appearance_dashboard);
        dashboard.setChecked(true);
        content.addView(dashboard, params());

        TextView fontLabel = new TextView(this);
        fontLabel.setText(R.string.terminal_appearance_font_size);
        fontLabel.setPadding(0, dp(12), 0, dp(4));
        content.addView(fontLabel, params());
        fontSizeValue = new TextView(this);
        content.addView(fontSizeValue, params());
        fontSize = new SeekBar(this);
        fontSize.setMax(22);
        fontSize.setProgress(4);
        fontSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                fontSizeValue.setText(getString(R.string.terminal_appearance_font_size_value, value + 10));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        content.addView(fontSize, params());
        fontSizeValue.setText(getString(R.string.terminal_appearance_font_size_value, 14));

        Button font = button(R.string.terminal_appearance_choose_font, content);
        font.setOnClickListener(view -> chooseDocument(REQUEST_FONT, "*/*"));
        Button systemFont = button(R.string.terminal_appearance_choose_system_font, content);
        systemFont.setOnClickListener(view -> chooseSystemFont());
        Button colors = button(R.string.terminal_appearance_import_colors, content);
        colors.setOnClickListener(view -> chooseDocument(REQUEST_COLORS, "*/*"));
        Button wallpaper = button(R.string.terminal_appearance_wallpaper, content);
        wallpaper.setOnClickListener(view -> chooseDocument(REQUEST_WALLPAPER, "image/*"));
        Button videoWallpaper = button(R.string.terminal_appearance_video_wallpaper, content);
        videoWallpaper.setOnClickListener(view -> chooseDocument(REQUEST_WALLPAPER_VIDEO, "video/*"));

        wallpaperMode = addSpinner(content, "Wallpaper framing",
            new String[] {"Show whole image (no black borders)", "Fill screen (center crop)"});
        wallpaperMode.setSelection(TerminalWallpaperController.shouldShowWholeImage(this) ? 0 : 1);

        wallpaperDimValue = new TextView(this);
        wallpaperDimValue.setPadding(0, dp(12), 0, dp(4));
        content.addView(wallpaperDimValue, params());
        wallpaperDim = new SeekBar(this);
        wallpaperDim.setMax(TerminalWallpaperController.MAX_DIM_PERCENT);
        wallpaperDim.setProgress(TerminalWallpaperController.getDimPercent(this));
        wallpaperDim.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                wallpaperDimValue.setText("Wallpaper dimming: " + value + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        wallpaperDimValue.setText("Wallpaper dimming: " + wallpaperDim.getProgress() + "%");
        content.addView(wallpaperDim, params());

        Button art = button(R.string.terminal_appearance_import_ascii, content);
        art.setOnClickListener(view -> chooseDocument(REQUEST_ASCII, "text/plain"));
        Button apply = button(R.string.terminal_appearance_apply, content);
        apply.setOnClickListener(view -> applySettings());
        Button restore = button(R.string.terminal_appearance_restore, content);
        restore.setOnClickListener(view -> confirmRestore());

        setContentView(scroll);
    }

    private Spinner addSpinner(LinearLayout parent, String labelText, String[] values) {
        TextView label = new TextView(this);
        label.setText(labelText);
        label.setPadding(0, dp(12), 0, dp(4));
        parent.addView(label, params());
        Spinner view = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        view.setAdapter(adapter);
        parent.addView(view, params());
        return view;
    }

    private Spinner addSpinner(LinearLayout parent, int labelId, String[] values) {
        TextView label = new TextView(this);
        label.setText(labelId);
        label.setPadding(0, dp(12), 0, dp(4));
        parent.addView(label, params());
        Spinner view = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        view.setAdapter(adapter);
        parent.addView(view, params());
        return view;
    }

    private Button button(int label, LinearLayout parent) {
        Button view = new Button(this);
        view.setText(label);
        LinearLayout.LayoutParams lp = params();
        lp.topMargin = dp(8);
        parent.addView(view, lp);
        return view;
    }

    private void applySettings() {
        String[] themeIds = TerminalAppearanceManager.getThemeIds();
        String[] cursors = {"block", "bar", "underline"};
        String[] layouts = {"single", "compact", "navigation"};
        String[] styles = {"default", "arrows-only", "arrows-all", "all", "none"};
        String[] banners = {"box", "minimal", "cyber"};
        String[] prompts = {"classic", "minimal", "compact", "powerline"};
        String[] icons = {"❯", "➜", "λ", "›", "❮", "▶", "$"};
        String[] frames = {"rounded", "minimal", "heavy", "dots"};
        String[] artIds = TerminalCustomizationManager.getAsciiIds();
        try {
            TerminalAppearanceManager.apply(themeIds[theme.getSelectedItemPosition()],
                cursors[cursor.getSelectedItemPosition()], blink.isChecked(),
                layouts[layout.getSelectedItemPosition()], styles[keyStyle.getSelectedItemPosition()],
                displayName.getText().toString(), banners[banner.getSelectedItemPosition()]);
            TerminalWallpaperController.saveSettings(this, wallpaperDim.getProgress(),
                wallpaperMode.getSelectedItemPosition() == 0);
            TerminalCustomizationManager.applyOptions(displayName.getText().toString(),
                prompts[promptStyle.getSelectedItemPosition()],
                icons[promptIcon.getSelectedItemPosition()],
                frames[promptFrame.getSelectedItemPosition()],
                artIds[asciiArt.getSelectedItemPosition()], dashboard.isChecked());

            TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this, false);
            if (preferences != null) {
                float sp = fontSize.getProgress() + 10;
                int px = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                    sp, getResources().getDisplayMetrics()));
                preferences.setFontSize(px);
            }
            Toast.makeText(this, R.string.terminal_appearance_saved, Toast.LENGTH_LONG).show();
            sendBroadcast(new Intent("com.termux.app.reload_style").setPackage("com.termux"));
        } catch (Exception error) {
            showError(error);
        }
    }

    private void chooseSystemFont() {
        List<File> fonts = TerminalAppearanceManager.getSystemFontFiles();
        if (fonts.isEmpty()) {
            Toast.makeText(this, R.string.terminal_appearance_no_system_fonts, Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[fonts.size()];
        for (int i = 0; i < fonts.size(); i++) labels[i] = fonts.get(i).getName();
        new AlertDialog.Builder(this)
            .setTitle(R.string.terminal_appearance_choose_system_font)
            .setItems(labels, (dialog, which) -> {
                try {
                    TerminalAppearanceManager.importSystemFont(fonts.get(which));
                    sendBroadcast(new Intent("com.termux.app.reload_style").setPackage("com.termux"));
                    Toast.makeText(this, R.string.terminal_appearance_font_saved, Toast.LENGTH_LONG).show();
                } catch (Exception error) {
                    showError(error);
                }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void chooseDocument(int requestCode, String mimeType) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mimeType);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, requestCode);
        } catch (RuntimeException error) {
            Toast.makeText(this, R.string.terminal_appearance_picker_error, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            if (requestCode == REQUEST_FONT) {
                TerminalAppearanceManager.importFont(this, uri);
                sendBroadcast(new Intent("com.termux.app.reload_style").setPackage("com.termux"));
                Toast.makeText(this, R.string.terminal_appearance_font_saved, Toast.LENGTH_LONG).show();
            } else if (requestCode == REQUEST_COLORS) {
                TerminalCustomizationManager.importColorScheme(this, uri);
                Toast.makeText(this, R.string.terminal_appearance_colors_saved, Toast.LENGTH_LONG).show();
            } else if (requestCode == REQUEST_WALLPAPER) {
                TerminalCustomizationManager.importWallpaper(this, uri);
                Toast.makeText(this, R.string.terminal_appearance_wallpaper_saved, Toast.LENGTH_LONG).show();
            } else if (requestCode == REQUEST_WALLPAPER_VIDEO) {
                TerminalCustomizationManager.importWallpaperVideo(this, uri);
                Toast.makeText(this, R.string.terminal_appearance_video_wallpaper_saved, Toast.LENGTH_LONG).show();
            } else if (requestCode == REQUEST_ASCII) {
                TerminalCustomizationManager.importAsciiArt(this, uri);
                Toast.makeText(this, R.string.terminal_appearance_ascii_saved, Toast.LENGTH_LONG).show();
            }
        } catch (Exception error) {
            showError(error);
        }
    }

    private void confirmRestore() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.terminal_appearance_restore)
            .setMessage(R.string.terminal_appearance_restore_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.terminal_appearance_restore, (dialog, which) -> {
                try {
                    TerminalCustomizationManager.restoreOriginals();
                    TerminalAppearanceManager.restoreOriginalAppearance();
                    TerminalWallpaperController.resetSettings(this);
                    TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this, false);
                    if (preferences != null)
                        preferences.setFontSize(TermuxAppSharedPreferences.getDefaultFontSizes(this)[0]);
                    wallpaperDim.setProgress(TerminalWallpaperController.DEFAULT_DIM_PERCENT);
                    wallpaperMode.setSelection(TerminalWallpaperController.DEFAULT_SHOW_WHOLE_IMAGE ? 0 : 1);
                    sendBroadcast(new Intent("com.termux.app.reload_style").setPackage("com.termux"));
                    Toast.makeText(this, R.string.terminal_appearance_restored, Toast.LENGTH_LONG).show();
                } catch (Exception error) {
                    showError(error);
                }
            }).show();
    }

    private void showError(Exception error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        new AlertDialog.Builder(this).setTitle(R.string.terminal_appearance_error)
            .setMessage(message).setPositiveButton(android.R.string.ok, null).show();
    }

    private LinearLayout.LayoutParams params() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
