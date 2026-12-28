package com.termux.app.storage;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

/**
 * One-time migration from the customized release to the standard Termux toolbar.
 * Existing user settings and private terminal-background files are intentionally preserved.
 */
public final class NormalTermuxUiMigration {

    private static final String PREFS_NAME = "termux_normal_ui_migration";
    private static final String KEY_TOOLBAR_RESTORED = "extra_keys_toolbar_restored_v1";

    private NormalTermuxUiMigration() {}

    public static void apply(Context context, TermuxAppSharedPreferences preferences) {
        if (context == null || preferences == null) return;

        SharedPreferences state = context.getApplicationContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        if (!state.getBoolean(KEY_TOOLBAR_RESTORED, false)) {
            // Restore the standard bottom toolbar on upgrade. Users can toggle it afterwards.
            preferences.setShowTerminalToolbar(true);
            state.edit().putBoolean(KEY_TOOLBAR_RESTORED, true).commit();
        }
    }
}
