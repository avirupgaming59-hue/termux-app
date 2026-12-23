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
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.storage.TerminalAppearanceManager;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

/** Common terminal customization in Settings; no shell commands need to be pasted. */
public class TerminalAppearanceActivity extends AppCompatActivity {
    private static final int REQUEST_FONT = 7401;
    private Spinner theme, cursor, layout, keyStyle, banner;
    private EditText displayName;
    private CheckBox blink;
    private SeekBar fontSize;
    private TextView fontSizeValue;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setTitle(R.string.terminal_appearance_title);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);

        TextView intro = new TextView(this);
        intro.setText(R.string.terminal_appearance_notice);
        intro.setTextSize(13);
        content.addView(intro, params());

        theme = addSpinner(content, R.string.terminal_appearance_theme,
            TerminalAppearanceManager.getThemeNames());
        cursor = addSpinner(content, R.string.terminal_appearance_cursor,
            new String[] {"Block", "Bar", "Underline"});
        layout = addSpinner(content, R.string.terminal_appearance_extra_keys,
            new String[] {"Compact", "Developer two-row", "Navigation"});
        keyStyle = addSpinner(content, R.string.terminal_appearance_key_style,
            new String[] {"Default", "Arrows only", "Arrows all", "All symbols", "None"});
        banner = addSpinner(content, R.string.terminal_appearance_banner,
            new String[] {"Box", "Minimal", "Cyber"});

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
        font.setOnClickListener(view -> chooseFont());
        Button apply = button(R.string.terminal_appearance_apply, content);
        apply.setOnClickListener(view -> applySettings());
        Button restore = button(R.string.terminal_appearance_restore, content);
        restore.setOnClickListener(view -> confirmRestore());

        setContentView(content);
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
        String[] layouts = {"compact", "developer", "navigation"};
        String[] styles = {"default", "arrows-only", "arrows-all", "all", "none"};
        String[] banners = {"box", "minimal", "cyber"};
        try {
            TerminalAppearanceManager.apply(themeIds[theme.getSelectedItemPosition()],
                cursors[cursor.getSelectedItemPosition()], blink.isChecked(),
                layouts[layout.getSelectedItemPosition()], styles[keyStyle.getSelectedItemPosition()],
                displayName.getText().toString(), banners[banner.getSelectedItemPosition()]);
            TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this, false);
            if (preferences != null) {
                float sp = fontSize.getProgress() + 10;
                int px = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                    sp, getResources().getDisplayMetrics()));
                preferences.setFontSize(px);
            }
            Toast.makeText(this, R.string.terminal_appearance_saved, Toast.LENGTH_LONG).show();
        } catch (Exception error) {
            showError(error);
        }
    }

    private void chooseFont() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_FONT);
        } catch (RuntimeException error) {
            Toast.makeText(this, R.string.terminal_appearance_picker_error, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_FONT || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        try {
            TerminalAppearanceManager.importFont(this, uri);
            Toast.makeText(this, R.string.terminal_appearance_font_saved, Toast.LENGTH_LONG).show();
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
                    TerminalAppearanceManager.restoreOriginalAppearance();
                    TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this, false);
                    if (preferences != null)
                        preferences.setFontSize(TermuxAppSharedPreferences.getDefaultFontSizes(this)[0]);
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
