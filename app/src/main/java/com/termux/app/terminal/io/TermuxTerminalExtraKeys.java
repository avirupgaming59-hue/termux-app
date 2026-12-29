package com.termux.app.terminal.io;

import android.annotation.SuppressLint;
import android.view.Gravity;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.view.TerminalView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class TermuxTerminalExtraKeys extends TerminalExtraKeys {

    private ExtraKeysInfo mExtraKeysInfo;

    final TermuxActivity mActivity;
    final TermuxTerminalViewClient mTermuxTerminalViewClient;
    final TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;

    private static final String LOG_TAG = "TermuxTerminalExtraKeys";

    public TermuxTerminalExtraKeys(TermuxActivity activity, @NonNull TerminalView terminalView,
                                   TermuxTerminalViewClient termuxTerminalViewClient,
                                   TermuxTerminalSessionActivityClient termuxTerminalSessionActivityClient) {
        super(terminalView);

        mActivity = activity;
        mTermuxTerminalViewClient = termuxTerminalViewClient;
        mTermuxTerminalSessionActivityClient = termuxTerminalSessionActivityClient;

        setExtraKeys();
    }


    /**
     * Set the terminal extra keys and style.
     */
    private void setExtraKeys() {
        mExtraKeysInfo = null;

        try {
            // The mMap stores the extra key and style string values while loading properties
            // Check {@link #getExtraKeysInternalPropertyValueFromValue(String)} and
            // {@link #getExtraKeysStyleInternalPropertyValueFromValue(String)}
            String extrakeys = (String) mActivity.getProperties().getInternalPropertyValue(TermuxPropertyConstants.KEY_EXTRA_KEYS, true);
            String extraKeysStyle = (String) mActivity.getProperties().getInternalPropertyValue(TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE, true);

            ExtraKeysConstants.ExtraKeyDisplayMap extraKeyDisplayMap = ExtraKeysInfo.getCharDisplayMapForStyle(extraKeysStyle);
            if (ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY.equals(extraKeyDisplayMap) && !TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE.equals(extraKeysStyle)) {
                Logger.logError(TermuxSharedProperties.LOG_TAG, "The style \"" + extraKeysStyle + "\" for the key \"" + TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE + "\" is invalid. Using default style instead.");
                extraKeysStyle = TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE;
            }

            mExtraKeysInfo = new ExtraKeysInfo(normalizeSingleToolbarRow(extrakeys),
                extraKeysStyle, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        } catch (JSONException e) {
            Logger.showToast(mActivity, "Could not load and set the \"" + TermuxPropertyConstants.KEY_EXTRA_KEYS + "\" property from the properties file: " + e.toString(), true);
            Logger.logStackTraceWithMessage(LOG_TAG, "Could not load and set the \"" + TermuxPropertyConstants.KEY_EXTRA_KEYS + "\" property from the properties file: ", e);

            try {
                mExtraKeysInfo = new ExtraKeysInfo(normalizeSingleToolbarRow(TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS),
                    TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            } catch (JSONException e2) {
                Logger.showToast(mActivity, "Can't create default extra keys",true);
                Logger.logStackTraceWithMessage(LOG_TAG, "Could create default extra keys: ", e);
                mExtraKeysInfo = null;
            }
        }
    }

    public ExtraKeysInfo getExtraKeysInfo() {
        return mExtraKeysInfo;
    }

    /**
     * Keep the configured toolbar keys in one row, remove all function-key buttons and
     * guarantee the four directional navigation keys without duplicating configured keys.
     */
    static String normalizeSingleToolbarRow(String configuredKeys) throws JSONException {
        JSONArray configuredRows = new JSONArray(configuredKeys);
        JSONArray configured = new JSONArray();

        // Flatten the configured rows and remove function-key buttons.
        for (int rowIndex = 0; rowIndex < configuredRows.length(); rowIndex++) {
            JSONArray currentRow = configuredRows.getJSONArray(rowIndex);
            for (int column = 0; column < currentRow.length(); column++) {
                Object item = currentRow.get(column);
                if (!isFunctionKey(item)) configured.put(item);
            }
        }

        // Match the standard Termux extra-keys default, in its documented order.
        // The '-' key keeps its standard swipe-up popup for '|'.
        Object[] defaultButtons = {
            "ESC",
            "/",
            new JSONObject().put("key", "-").put("popup", "|"),
            "HOME",
            "UP",
            "END",
            "PGUP",
            "TAB",
            "CTRL",
            "ALT",
            "LEFT",
            "DOWN",
            "RIGHT",
            "PGDN"
        };

        JSONArray singleRow = new JSONArray();
        for (Object defaultButton : defaultButtons) {
            String key = getToolbarKey(defaultButton);
            int existingIndex = findToolbarKey(configured, key);
            singleRow.put(existingIndex >= 0 ? configured.get(existingIndex) : defaultButton);
        }

        // Keep user-defined extra keys after the standard Termux keys.
        // Standard keys are emitted only once, even if the saved layout repeats them.
        for (int i = 0; i < configured.length(); i++) {
            Object item = configured.get(i);
            String key = getToolbarKey(item);
            if (key == null || !isDefaultToolbarKey(key)) singleRow.put(item);
        }

        JSONArray result = new JSONArray();
        result.put(singleRow);
        return result.toString();
    }

    private static boolean isFunctionKey(Object item) {
        String key = getToolbarKey(item);
        return key != null && key.matches("(?i)F(?:[1-9]|1[0-2])");
    }

    private static String getToolbarKey(Object item) {
        if (item instanceof String) return (String) item;
        if (item instanceof JSONObject) return ((JSONObject) item).optString("key", null);
        return null;
    }

    private static int findToolbarKey(JSONArray row, String key) throws JSONException {
        for (int i = 0; i < row.length(); i++) {
            String existingKey = getToolbarKey(row.get(i));
            if (existingKey != null && sameToolbarKey(existingKey, key)) return i;
        }
        return -1;
    }

    private static boolean isDefaultToolbarKey(String key) {
        String[] defaultKeys = {
            "ESC", "/", "-", "HOME", "UP", "END", "PGUP",
            "TAB", "CTRL", "ALT", "LEFT", "DOWN", "RIGHT", "PGDN"
        };
        for (String defaultKey : defaultKeys) {
            if (sameToolbarKey(key, defaultKey)) return true;
        }
        return false;
    }

    private static boolean sameToolbarKey(String first, String second) {
        return canonicalToolbarKey(first).equals(canonicalToolbarKey(second));
    }

    private static String canonicalToolbarKey(String key) {
        String value = key.toUpperCase(java.util.Locale.ROOT);
        switch (value) {
            case "ESCAPE": return "ESC";
            case "CONTROL": return "CTRL";
            case "LT": return "LEFT";
            case "RT": return "RIGHT";
            case "DN": return "DOWN";
            case "PAGEUP":
            case "PAGE_UP":
            case "PAGE UP":
            case "PAGE-UP": return "PGUP";
            case "PAGEDOWN":
            case "PAGE_DOWN":
            case "PAGE DOWN":
            case "PAGE-DOWN": return "PGDN";
            default: return value;
        }
    }

        @SuppressLint("RtlHardcoded")
    @Override
    public void onTerminalExtraKeyButtonClick(View view, String key, boolean ctrlDown, boolean altDown, boolean shiftDown, boolean fnDown) {
        if ("KEYBOARD".equals(key)) {
            if(mTermuxTerminalViewClient != null)
                mTermuxTerminalViewClient.onToggleSoftKeyboardRequest();
        } else if ("DRAWER".equals(key)) {
            DrawerLayout drawerLayout = mTermuxTerminalViewClient.getActivity().getDrawer();
            if (drawerLayout.isDrawerOpen(Gravity.LEFT))
                drawerLayout.closeDrawer(Gravity.LEFT);
            else
                drawerLayout.openDrawer(Gravity.LEFT);
        } else if ("PASTE".equals(key)) {
            if(mTermuxTerminalSessionActivityClient != null)
                mTermuxTerminalSessionActivityClient.onPasteTextFromClipboard(null);
        }  else if ("SCROLL".equals(key)) {
            TerminalView terminalView = mTermuxTerminalViewClient.getActivity().getTerminalView();
            if (terminalView != null && terminalView.mEmulator != null)
                terminalView.mEmulator.toggleAutoScrollDisabled();
        } else {
            super.onTerminalExtraKeyButtonClick(view, key, ctrlDown, altDown, shiftDown, fnDown);
        }
    }

}
