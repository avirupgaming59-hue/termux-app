package com.termux.app.fragments.settings;

import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.termux.R;
import com.termux.app.NeonPaletteGenerator;
import com.termux.app.TerminalBackgroundManager;
import com.termux.app.TermuxActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Settings for a private terminal wallpaper with an automatically generated neon palette. */
@Keep
public class TerminalBackgroundPreferencesFragment extends PreferenceFragmentCompat {

    private static final long MAX_IMAGE_BYTES = 40L * 1024L * 1024L;

    private ActivityResultLauncher<String[]> mImagePicker;
    private ExecutorService mIoExecutor;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private Preference mRemovePreference;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mIoExecutor = Executors.newSingleThreadExecutor();
        mImagePicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            this::onImageSelected
        );
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.terminal_background_preferences, rootKey);

        Preference choose = findPreference("terminal_background_choose");
        mRemovePreference = findPreference("terminal_background_remove");

        if (choose != null) {
            choose.setOnPreferenceClickListener(preference -> {
                if (mImagePicker != null) mImagePicker.launch(new String[] {"image/*"});
                return true;
            });
        }

        if (mRemovePreference != null) {
            mRemovePreference.setOnPreferenceClickListener(preference -> {
                removeBackground();
                return true;
            });
        }
        updatePreferenceState();
    }

    private void onImageSelected(Uri uri) {
        if (uri == null || !isAdded() || mIoExecutor == null) return;
        final android.content.Context appContext = requireContext().getApplicationContext();
        try {
            mIoExecutor.execute(() -> importImage(appContext, uri));
        } catch (RuntimeException e) {
            showToast(R.string.terminal_background_error);
        }
    }

    private void importImage(android.content.Context context, Uri uri) {
        File directory = TerminalBackgroundManager.getDirectory(context);
        File stagedImage = new File(directory, "background.import");
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) {
                throw new IOException("Unable to create private background directory");
            }

            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(stagedImage, false)) {
                if (input == null) throw new IOException("Unable to read selected image");
                copyBounded(input, output, MAX_IMAGE_BYTES);
                output.flush();
            }

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(stagedImage.getAbsolutePath(), bounds);
            long pixels = (long) bounds.outWidth * (long) bounds.outHeight;
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
                bounds.outWidth > 30000 || bounds.outHeight > 30000 || pixels > 250000000L) {
                throw new IOException("Unsupported image dimensions");
            }

            Properties palette = NeonPaletteGenerator.generate(stagedImage);

            // Disable the previous image/palette pair while both new files are atomically replaced.
            TerminalBackgroundManager.setEnabled(context, false);
            writeImageAtomically(stagedImage, TerminalBackgroundManager.getImageFile(context));
            writePaletteAtomically(palette, TerminalBackgroundManager.getPaletteFile(context));
            TerminalBackgroundManager.setEnabled(context, true);
            stagedImage.delete();

            mMainHandler.post(() -> {
                if (!isAdded()) return;
                updatePreferenceState();
                TermuxActivity.updateTermuxActivityStyling(context, false);
                Toast.makeText(requireContext(), R.string.terminal_background_applied, Toast.LENGTH_SHORT).show();
            });
        } catch (Exception e) {
            stagedImage.delete();
            mMainHandler.post(() -> {
                if (isAdded()) Toast.makeText(requireContext(), R.string.terminal_background_error, Toast.LENGTH_LONG).show();
            });
        }
    }

    private static void writeImageAtomically(File source, File destination) throws IOException {
        AtomicFile atomicFile = new AtomicFile(destination);
        FileOutputStream output = atomicFile.startWrite();
        boolean completed = false;
        try (FileInputStream input = new FileInputStream(source)) {
            copyBounded(input, output, MAX_IMAGE_BYTES);
            atomicFile.finishWrite(output);
            completed = true;
        } finally {
            if (!completed) atomicFile.failWrite(output);
        }
    }

    private static void writePaletteAtomically(Properties properties, File destination) throws IOException {
        AtomicFile atomicFile = new AtomicFile(destination);
        FileOutputStream output = atomicFile.startWrite();
        boolean completed = false;
        try {
            properties.store(output, "Generated automatically from the selected terminal background image");
            atomicFile.finishWrite(output);
            completed = true;
        } finally {
            if (!completed) atomicFile.failWrite(output);
        }
    }

    private static void copyBounded(InputStream input, FileOutputStream output, long maxBytes) throws IOException {
        byte[] buffer = new byte[32768];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > maxBytes) throw new IOException("Selected image is too large");
            output.write(buffer, 0, count);
        }
    }

    private void removeBackground() {
        if (!isAdded()) return;
        android.content.Context context = requireContext().getApplicationContext();
        try {
            TerminalBackgroundManager.setEnabled(context, false);
            File image = TerminalBackgroundManager.getImageFile(context);
            File palette = TerminalBackgroundManager.getPaletteFile(context);
            File staged = new File(TerminalBackgroundManager.getDirectory(context), "background.import");
            image.delete();
            palette.delete();
            staged.delete();
            TermuxActivity.updateTermuxActivityStyling(context, false);
            updatePreferenceState();
            Toast.makeText(requireContext(), R.string.terminal_background_removed, Toast.LENGTH_SHORT).show();
        } catch (IOException e) {
            Toast.makeText(requireContext(), R.string.terminal_background_error, Toast.LENGTH_LONG).show();
        }
    }

    private void updatePreferenceState() {
        if (!isAdded() || mRemovePreference == null) return;
        boolean enabled = TerminalBackgroundManager.isEnabled(requireContext());
        mRemovePreference.setEnabled(enabled);
        mRemovePreference.setSummary(enabled
            ? R.string.terminal_background_remove_summary_active
            : R.string.terminal_background_remove_summary_inactive);
    }

    private void showToast(int messageResId) {
        mMainHandler.post(() -> {
            if (isAdded()) Toast.makeText(requireContext(), messageResId, Toast.LENGTH_LONG).show();
        });
    }

    @Override
    public void onDestroy() {
        if (mIoExecutor != null) mIoExecutor.shutdown();
        super.onDestroy();
    }
}
