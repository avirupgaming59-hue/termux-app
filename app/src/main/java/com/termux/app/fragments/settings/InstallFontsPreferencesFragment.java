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
import com.termux.app.security.TermuxSecurityPolicy;
import com.termux.app.storage.TermuxTemporaryStorageManager;
import com.termux.app.storage.AdaptiveStorageEngine;

import org.json.JSONException;

import java.io.IOException;
import java.lang.ref.WeakReference;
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

    private static final ExecutorService CATALOG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    // Kept per fragment because font installation is a user-started operation.
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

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

        WeakReference<InstallFontsPreferencesFragment> target = new WeakReference<>(this);
        Context appContext = requireContext().getApplicationContext();
        CATALOG_EXECUTOR.execute(() -> loadCatalogsInBackground(target, appContext));
    }

    /**
     * Runs without retaining the Fragment or its Activity while a remote catalogue is loading.
     */
    private static void loadCatalogsInBackground(
            WeakReference<InstallFontsPreferencesFragment> target, Context appContext) {
        List<NerdFontInstaller.FontAsset> nerdFonts = new ArrayList<>();
        List<NerdFontInstaller.FontAsset> additionalFonts = new ArrayList<>();
        // Clean stale font archives before loading the font catalogue.
        TermuxTemporaryStorageManager.cleanupStaleFontInstallerFiles(appContext);
        boolean advancedProtectionEnabled = TermuxSecurityPolicy.isAdvancedProtectionEnabled(appContext);
        String nerdError = null;
        String additionalError = null;
        try {
            nerdFonts = NerdFontInstaller.fetchLatestFonts();
        } catch (IOException | JSONException error) {
            nerdError = error.getMessage();
        }
        if (!advancedProtectionEnabled) {
            try {
                additionalFonts = NerdFontInstaller.loadAdditionalFontCatalog(appContext);
            } catch (IOException | JSONException error) {
                additionalError = error.getMessage();
            }
        }

        final List<NerdFontInstaller.FontAsset> finalNerd = nerdFonts;
        final List<NerdFontInstaller.FontAsset> finalAdditional = additionalFonts;
        final String finalNerdError = nerdError;
        final String finalAdditionalError = additionalError;
        final boolean finalAdvancedProtectionEnabled = advancedProtectionEnabled;

        MAIN_HANDLER.post(() -> {
            InstallFontsPreferencesFragment fragment = target.get();
            if (fragment == null || !fragment.isAdded()) return;
            fragment.renderCatalogs(finalNerd, finalAdditional, finalNerdError,
                finalAdditionalError, finalAdvancedProtectionEnabled);
        });
    }

    private void renderCatalogs(List<NerdFontInstaller.FontAsset> finalNerd,
                               List<NerdFontInstaller.FontAsset> finalAdditional,
                               String finalNerdError, String finalAdditionalError,
                               boolean finalAdvancedProtectionEnabled) {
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

        if (finalAdvancedProtectionEnabled) {
            addInformationPreference(googleCategory, R.string.google_fonts_unavailable,
                R.string.advanced_protection_font_policy_summary);
            addInformationPreference(developerCategory, R.string.developer_fonts_unavailable,
                R.string.advanced_protection_font_policy_summary);
        } else {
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
        }
    }

    private void addFontPreferences(PreferenceCategory category, List<NerdFontInstaller.FontAsset> fonts) {
        for (NerdFontInstaller.FontAsset font : fonts) {
            Preference item = new Preference(requireContext());
            item.setTitle(font.displayName);
            item.setSummary(getString(R.string.font_option_summary, font.source,
                Math.max(1L, (font.size + 1023L) / 1024L)));
            item.setKey("prime_font_" + font.source.replaceAll("[^A-Za-z0-9]", "_")
                + "_" + font.name.replaceAll("[^A-Za-z0-9]", "_"));
            item.setOnPreferenceClickListener(preference -> {
                installSelectedFont(font);
                return true;
            });
            category.addPreference(item);
        }
    }

    private void addInformationPreference(PreferenceCategory category, int title, int summary) {
        Preference information = new Preference(requireContext());
        information.setTitle(title);
        information.setSummary(summary);
        information.setSelectable(false);
        category.addPreference(information);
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
                AdaptiveStorageEngine.schedule(appContext);
                MAIN_HANDLER.post(() -> {
                    if (progress.isShowing()) progress.dismiss();
                    Toast.makeText(activity, R.string.nerd_font_install_success, Toast.LENGTH_LONG).show();
                    activity.finish();
                    MAIN_HANDLER.postDelayed(
                        () -> TermuxActivity.updateTermuxActivityStyling(appContext, true), 700L);
                });
            } catch (IOException | RuntimeException error) {
                MAIN_HANDLER.post(() -> {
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
