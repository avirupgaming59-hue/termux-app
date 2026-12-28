package com.termux.app.storage;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

import java.io.File;

/**
 * One-time migration from the custom Neon build back to normal Termux UI defaults.
 * Existing terminal settings are preserved; only the old Neon feature is disabled
 * and the standard extra-keys toolbar is restored once for affected installations.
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
            // Repair installs that carried a hidden-toolbar setting from the customized release.
            // Users can toggle the toolbar normally after this one-time migration.
            preferences.setShowTerminalToolbar(true);
            state.edit().putBoolean(KEY_TOOLBAR_RESTORED, true).commit();
        }

        File neonEnabledMarker = new File(
            new File(context.getApplicationContext().getFilesDir(), "terminal-background"),
            "enabled"
        );
        if (neonEnabledMarker.exists()) {
            // Keep private image files untouched, but never apply their generated palette.
            //noinspection ResultOfMethodCallIgnored
            neonEnabledMarker.delete();
        }
    }
}
