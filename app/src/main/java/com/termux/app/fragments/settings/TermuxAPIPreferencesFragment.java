package com.termux.app.fragments.settings;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.Keep;
import androidx.preference.Preference;
import androidx.preference.PreferenceDataStore;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.app.TermuxService;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxAPIAppSharedPreferences;

@Keep
public class TermuxAPIPreferencesFragment extends PreferenceFragmentCompat {

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(TermuxAPIPreferencesDataStore.getInstance(context));

        setPreferencesFromResource(R.xml.termux_api_preferences, rootKey);
        configureAPICommandLauncher();
    }

    private void configureAPICommandLauncher() {
        Preference installPreference = findPreference("api_cli_install");
        if (installPreference != null) {
            installPreference.setOnPreferenceClickListener(preference -> {
                launchAPIShell("pkg install termux-api", true);
                return true;
            });
        }

        bindAPICommandPreferences(getPreferenceScreen());
    }

    private void bindAPICommandPreferences(PreferenceGroup group) {
        if (group == null) return;

        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);

            if (preference instanceof PreferenceGroup) {
                bindAPICommandPreferences((PreferenceGroup) preference);
            } else if (preference.getKey() != null && preference.getKey().startsWith("api_cmd_")) {
                String command = preference.getTitle().toString();
                preference.setOnPreferenceClickListener(clickedPreference -> {
                    launchAPIShell(command, false);
                    return true;
                });
            }
        }
    }

    /**
     * Open a new foreground Termux session for a fixed API command.
     * Command arguments are read as a Bash array; user input is never evaluated as shell code.
     */
    private void launchAPIShell(String command, boolean installCLI) {
        Context context = requireContext();
        String script;

        if (installCLI) {
            script = "pkg install termux-api\n" +
                "api_install_status=$?\n" +
                "printf '\\nTermux:API CLI install finished (exit %s).\\n' \"$api_install_status\"\n" +
                "exec bash -i\n";
        } else {
            String argsExpansion = "$" + "{api_args[@]}";
            script = "set +e\n" +
                "api_command='" + command + "'\n" +
                "printf '\\nTermux:API command: %s\\n' \"$api_command\"\n" +
                "if ! command -v \"$api_command\" >/dev/null 2>&1; then\n" +
                "  echo 'The CLI package is missing. Use Install / update Termux:API command package in Settings.'\n" +
                "else\n" +
                "  read -r -p 'Arguments (space-separated; press Enter for none): ' -a api_args\n" +
                "  \"$api_command\" \"" + argsExpansion + "\"\n" +
                "  api_status=$?\n" +
                "  printf '\\nCommand exit code: %s\\n' \"$api_status\"\n" +
                "fi\n" +
                "printf '\\nInteractive shell ready. Continue working here.\\n'\n" +
                "exec bash -i\n";
        }

        Intent intent = new Intent(context, TermuxService.class);
        intent.setAction(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.ACTION_SERVICE_EXECUTE);
        intent.setData(new Uri.Builder()
            .scheme(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE)
            .path(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash")
            .build());
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_ARGUMENTS, new String[]{"-lc", script});
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_RUNNER,
            ExecutionCommand.Runner.TERMINAL_SESSION.getName());
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_SESSION_ACTION,
            String.valueOf(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY));
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_SHELL_CREATE_MODE,
            ExecutionCommand.ShellCreateMode.ALWAYS.getMode());
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_SHELL_NAME,
            "Termux:API - " + (installCLI ? "Install CLI" : command));
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_COMMAND_LABEL,
            "Termux:API - " + (installCLI ? "Install CLI" : command));
        intent.putExtra(TermuxConstants.TERMUX_APP.TERMUX_SERVICE.EXTRA_WORKDIR, TermuxConstants.TERMUX_HOME_DIR_PATH);

        try {
            context.startService(intent);
        } catch (RuntimeException e) {
            Toast.makeText(context, "Could not open the Termux terminal: " + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
    }

}

class TermuxAPIPreferencesDataStore extends PreferenceDataStore {

    private final Context mContext;
    private final TermuxAPIAppSharedPreferences mPreferences;

    private static TermuxAPIPreferencesDataStore mInstance;

    private TermuxAPIPreferencesDataStore(Context context) {
        mContext = context;
        mPreferences = TermuxAPIAppSharedPreferences.build(context, true);
    }

    public static synchronized TermuxAPIPreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new TermuxAPIPreferencesDataStore(context);
        }
        return mInstance;
    }

}
