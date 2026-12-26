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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Offers terminal-safe font families from multiple verified open-source catalogues.
 * Only the chosen font file is downloaded.
 */
@Keep
public class InstallFontsPreferencesFragment extends PreferenceFragmentCompat {

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private PreferenceCategory nerdCategory;
    private PreferenceCategory googleCategory;
    private PreferenceCategory developerCategory;
    private Preference loadingPreference;
    private boolean installInProgress;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(requireContext());
        setPreferenceScreen(screen);

        nerdCategory = new PreferenceCategory(requireContext());
        nerdCategory.setTitle(R.string.nerd_fonts_category_title);
        screen.addPreference(nerdCategory);

        googleCategory = new PreferenceCategory(requireContext());
        googleCategory.setTitle(R.string.google_fonts_category_title);
        screen.addPreference(googleCategory);

        developerCategory = new PreferenceCategory(requireContext());
        developerCategory.setTitle(R.string.developer_fonts_category_title);
        screen.addPreference(developerCategory);

        loadingPreference = new Preference(requireContext());
        loadingPreference.setSelectable(false);
        loadingPreference.setTitle(R.string.font_catalog_loading);
        loadingPreference.setSummary(R.string.font_catalog_loading_summary);
        nerdCategory.addPreference(loadingPreference);

        Activity activity = getActivity();
        if (activity != null) activity.setTitle(R.string.install_fonts_title);
        loadCatalogs();
    }

    private void loadCatalogs() {
        nerdCategory.removeAll();
        googleCategory.removeAll();
        developerCategory.removeAll();
        loadingPreference.setSelectable(false);
        loadingPreference.setTitle(R.string.font_catalog_loading);
        loadingPreference.setSummary(R.string.font_catalog_loading_summary);
        nerdCategory.addPreference(loadingPreference);

        final Context appContext = requireContext().getApplicationContext();
        worker.execute(() -> {
            List<NerdFontInstaller.FontAsset> nerdFonts = new ArrayList<>();
            List<NerdFontInstaller.FontAsset> additionalFonts = new ArrayList<>();
            String nerdError = null;
            String additionalError = null;
            try {
                nerdFonts = NerdFontInstaller.fetchLatestFonts();
            } catch (IOException | JSONException error) {
                nerdError = error.getMessage();
            }
            try {
                additionalFonts = NerdFontInstaller.loadAdditionalFontCatalog(appContext);
            } catch (IOException | JSONException error) {
                additionalError = error.getMessage();
            }
            final List<NerdFontInstaller.FontAsset> finalNerd = nerdFonts;
            final List<NerdFontInstaller.FontAsset> finalAdditional = additionalFonts;
            final String finalNerdError = nerdError;
            final String finalAdditionalError = additionalError;

            mainHandler.post(() -> {
                if (!isAdded()) return;
                nerdCategory.removeAll();
                googleCategory.removeAll();
                developerCategory.removeAll();

                if (!finalNerd.isEmpty()) {
                    nerdCategory.setTitle(getString(R.string.nerd_fonts_category_count, finalNerd.size()));
                    addFontPreferences(nerdCategory, finalNerd);
                } else {
                    addRetryPreference(nerdCategory, R.string.nerd_fonts_load_failed,
                        finalNerdError == null ? getString(R.string.nerd_fonts_retry) : finalNerdError);
                }

                List<NerdFontInstaller.FontAsset> google = new ArrayList<>();
                List<NerdFontInstaller.FontAsset> developer = new ArrayList<>();
                for (NerdFontInstaller.FontAsset font : finalAdditional) {
                    if ("Google Fonts".equals(font.source)) google.add(font);
                    else if ("Developer Fonts".equals(font.source)) developer.add(font);
                }

                if (!google.isEmpty()) {
                    googleCategory.setTitle(getString(R.string.google_fonts_category_count, google.size()));
                    addFontPreferences(googleCategory, google);
                } else {
                    addRetryPreference(googleCategory, R.string.google_fonts_unavailable,
                        finalAdditionalError == null ? getString(R.string.font_catalog_unavailable) : finalAdditionalError);
                }

                if (!developer.isEmpty()) {
                    developerCategory.setTitle(getString(R.string.developer_fonts_category_count, developer.size()));
                    addFontPreferences(developerCategory, developer);
                } else {
                    addRetryPreference(developerCategory, R.string.developer_fonts_unavailable,
                        finalAdditionalError == null ? getString(R.string.font_catalog_unavailable) : finalAdditionalError);
                }
            });
        });
    }

    private void addFontPreferences(PreferenceCategory category, List<NerdFontInstaller.FontAsset> fonts) {
        for (NerdFontInstaller.FontAsset font : fonts) {
            Preference item = new Preference(requireContext());
            item.setTitle(font.displayName);
            item.setSummary(R.string.nerd_font_prime_preview);
            item.setKey("prime_font_" + font.source.replaceAll("[^A-Za-z0-9]", "_")
                + "_" + font.name.replaceAll("[^A-Za-z0-9]", "_"));
            item.setOnPreferenceClickListener(preference -> {
                installSelectedFont(font);
                return true;
            });
            category.addPreference(item);
        }
    }

    private void addRetryPreference(PreferenceCategory category, int title, String summary) {
        Preference retry = new Preference(requireContext());
        retry.setTitle(title);
        retry.setSummary(summary == null || summary.isEmpty()
            ? getString(R.string.font_catalog_unavailable) : summary);
        retry.setOnPreferenceClickListener(preference -> {
            loadCatalogs();
            return true;
        });
        category.addPreference(retry);
    }

    private void installSelectedFont(NerdFontInstaller.FontAsset font) {
        Activity activity = getActivity();
        if (activity == null || activity.isFinishing() || installInProgress) return;
        installInProgress = true;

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
                    if (progress.isShowing()) progress.dismiss();
                    Toast.makeText(activity, R.string.nerd_font_install_success, Toast.LENGTH_LONG).show();
                    activity.finish();
                    mainHandler.postDelayed(
                        () -> TermuxActivity.updateTermuxActivityStyling(appContext, true), 700L);
                });
            } catch (IOException error) {
                mainHandler.post(() -> {
                    if (progress.isShowing()) progress.dismiss();
                    installInProgress = false;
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
