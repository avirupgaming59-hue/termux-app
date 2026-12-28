package com.termux.app;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Private storage locations for the optional image-driven terminal background. */
public final class TerminalBackgroundManager {

    private static final String DIRECTORY_NAME = "terminal-background";
    private static final String IMAGE_FILE_NAME = "background.img";
    private static final String PALETTE_FILE_NAME = "neon-colors.properties";
    private static final String ENABLED_FILE_NAME = "enabled";

    private TerminalBackgroundManager() { }

    public static File getDirectory(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), DIRECTORY_NAME);
    }

    public static File getImageFile(Context context) {
        return new File(getDirectory(context), IMAGE_FILE_NAME);
    }

    public static File getPaletteFile(Context context) {
        return new File(getDirectory(context), PALETTE_FILE_NAME);
    }

    private static File getEnabledFile(Context context) {
        return new File(getDirectory(context), ENABLED_FILE_NAME);
    }

    public static boolean isEnabled(Context context) {
        // A previous migration in 0.118.26 removed the marker but left the user's image
        // and palette files intact. Treat that complete pair as an enabled background so
        // an upgrade can recover the user's saved appearance instead of losing it.
        return getImageFile(context).isFile() && getPaletteFile(context).isFile();
    }

    public static void setEnabled(Context context, boolean enabled) throws IOException {
        File marker = getEnabledFile(context);
        if (!enabled) {
            if (marker.exists() && !marker.delete()) {
                throw new IOException("Unable to disable terminal background");
            }
            return;
        }

        File directory = getDirectory(context);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Unable to create terminal background directory");
        }

        try (FileOutputStream output = new FileOutputStream(marker, false)) {
            output.write('1');
            output.flush();
        }
    }
}
