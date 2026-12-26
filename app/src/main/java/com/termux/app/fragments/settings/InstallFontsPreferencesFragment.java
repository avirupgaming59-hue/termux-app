package com.termux.app.fragments.settings;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.Keep;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import com.termux.R;
import com.termux.app.TermuxActivity;

import org.json.JSONException;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lists every installable Nerd Font family from the current upstream release.
 * Font binaries are fetched only after the user taps a family.
 */
@Keep
public class InstallFontsPreferencesFragment extends PreferenceFragmentCompat {

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private PreferenceCategory fontCategory;
    private Preference statusPreference;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(requireContext());
        setPreferenceScreen(screen);

        fontCategory = new PreferenceCategory(requireContext());
        fontCategory.setTitle(R.string.nerd_fonts_category_title);
        screen.addPreference(fontCategory);

        statusPreference = new Preference(requireContext());
        statusPreference.setSelectable(false);
        statusPreference.setTitle(R.string.nerd_fonts_loading);
        statusPreference.setSummary(R.string.nerd_fonts_loading_summary);
        fontCategory.addPreference(statusPreference);

        Activity activity = getActivity();
        if (activity != null) activity.setTitle(R.string.install_fonts_title);

        loadCatalog();
    }

    private void loadCatalog() {
        statusPreference.setTitle(R.string.nerd_fonts_loading);
        statusPreference.setSummary(R.string.nerd_fonts_loading_summary);
        statusPreference.setSelectable(false);
        fontCategory.removeAll();
        fontCategory.addPreference(statusPreference);

        worker.execute(() -> {
            try {
                List<NerdFontInstaller.FontAsset> fonts = NerdFontInstaller.fetchLatestFonts();
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    fontCategory.removeAll();
                    if (fonts.isEmpty()) {
                        showCatalogError();
                        return;
                    }

                    fontCategory.setTitle(getString(R.string.nerd_fonts_category_count, fonts.size()));
                    for (NerdFontInstaller.FontAsset font : fonts) {
                        Preference item = new Preference(requireContext());
                        item.setTitle(font.displayName);
                        item.setSummary(R.string.nerd_font_prime_preview);
                        item.setKey("nerd_font_" + font.name.replaceAll("[^A-Za-z0-9_]", "_"));
                        item.setOnPreferenceClickListener(preference -> {
                            installSelectedFont(font);
                            return true;
                        });
                        fontCategory.addPreference(item);
                    }
                });
            } catch (IOException | JSONException error) {
                mainHandler.post(() -> {
                    if (isAdded()) showCatalogError();
                });
            }
        });
    }

    private void showCatalogError() {
        fontCategory.removeAll();
        Preference retry = new Preference(requireContext());
        retry.setTitle(R.string.nerd_fonts_load_failed);
        retry.setSummary(R.string.nerd_fonts_retry);
        retry.setOnPreferenceClickListener(preference -> {
            loadCatalog();
            return true;
        });
        fontCategory.addPreference(retry);
    }

    private void installSelectedFont(NerdFontInstaller.FontAsset font) {
        Activity activity = getActivity();
        if (activity == null) return;

        ProgressDialog progress = new ProgressDialog(activity);
        progress.setTitle(R.string.nerd_font_installing_title);
        progress.setMessage(getString(R.string.nerd_font_installing_message, font.displayName));
        progress.setIndeterminate(true);
        progress.setCancelable(false);
        progress.show();

        worker.execute(() -> {
            try {
                Context appContext = activity.getApplicationContext();
                NerdFontInstaller.downloadAndInstall(appContext, font);
                mainHandler.post(() -> {
                    progress.dismiss();
                    Toast.makeText(activity, R.string.nerd_font_install_success, Toast.LENGTH_LONG).show();
                    // The terminal unregisters its receiver while stopped. Finish Settings first,
                    // then reload styling after the terminal has resumed and registered it again.
                    activity.finish();
                    mainHandler.postDelayed(
                        () -> TermuxActivity.updateTermuxActivityStyling(appContext, true), 700L);
                });
            } catch (IOException error) {
                mainHandler.post(() -> {
                    progress.dismiss();
                    if (!activity.isFinishing()) {
                        Toast.makeText(activity, R.string.nerd_font_install_failed, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    @Override
    public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

}
