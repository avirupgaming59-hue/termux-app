package com.termux.app.storage;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** GUI controls for prompt, MOTD, ASCII art, custom Termux palettes and wallpaper. */
public final class TerminalCustomizationManager {
    private static final String PROMPT_BEGIN = "# BEGIN TERMUX GUI PROMPT";
    private static final String PROMPT_END = "# END TERMUX GUI PROMPT";
    private static final String MOTD_BEGIN = "# BEGIN TERMUX GUI MOTD";
    private static final String MOTD_END = "# END TERMUX GUI MOTD";
    private static final String BACKUP = "appearance-extras-originals";
    private static final int MAX_THEME_BYTES = 64 * 1024;
    private static final int MAX_ART_BYTES = 64 * 1024;
    private static final long MAX_BACKGROUND_BYTES = 24L * 1024L * 1024L;
    private static final long MAX_BACKGROUND_VIDEO_DURATION_MS = 10000L;

    private static final String[] ART_NAMES = {
        "Minimal", "Cat", "Hello Kitty", "Tux", "Heart", "Arch", "Robot", "Ghost", "Rocket", "Dragon"
    };
    private static final String[] ART_IDS = {
        "minimal", "cat", "hello-kitty", "tux", "heart", "arch", "robot", "ghost", "rocket", "dragon"
    };
    private static final String[] ART = {
        "      .----.\n     / .--. \\\n    | |    | |\n    | |    | |\n     \\ '--' /\n      '----'",
        " /\\_/\\\\\n( o.o )\n > ^ <",
        "  .-''''-.\n /  .--.  \\\n|  (    )  |\n \\  '--'  /\n  '------'",
        "  .-.\n (o o)\n  |=|\n __|__\n/     \\\\",
        " .:::.   .::.\n::::::. .::::::\n':::::::::::::'\n  ':::::::::'\n    ':::::'\n      ':'",
        "      /\\\n     /  \\\n    / /\\ \\\n   / ____ \\\n  /_/    \\_\\",
        "  [======]\n  | o  o |\n  |  __  |\n  |______|\n  /|____|\\",
        "   .-.-.\n  (     )\n   '-.-'\n    /|\\\n   /_|_\\",
        "       /\\\n      /  \\\n     /____\\\n       ||\n      /||\\\n     /_||_\\",
        "      / \\  //\\\n     |   \\//  |\n      \\       /\n       \\_____/\n       /  _  \\"
    };
    private static final String[] COLOR_KEYS = {
        "background", "foreground", "cursor",
        "color0", "color1", "color2", "color3", "color4", "color5", "color6", "color7",
        "color8", "color9", "color10", "color11", "color12", "color13", "color14", "color15"
    };

    private TerminalCustomizationManager() {}

    public static String[] getAsciiNames() { return ART_NAMES.clone(); }
    public static String[] getAsciiIds() { return ART_IDS.clone(); }

    /** Read the saved user-facing shell label. */
    public static String getCurrentDisplayName() {
        File file = new File(TermuxConstants.TERMUX_HOME_DIR, ".termux_user");
        if (!file.isFile()) return "";
        try {
            return TerminalAppearanceManager.validateDisplayName(readUtf8(file, 4096).trim());
        } catch (IOException ignored) {
            return "";
        }
    }

    public static void applyOptions(String displayName, String promptStyle, String promptIcon,
                                    String frameStyle, String artId, boolean dashboard)
        throws IOException {
        String safeName = TerminalAppearanceManager.validateDisplayName(displayName);
        String safeIcon = validatePromptIcon(promptIcon);
        if (!"minimal".equals(promptStyle) && !"compact".equals(promptStyle) &&
            !"classic".equals(promptStyle) && !"powerline".equals(promptStyle))
            throw new IOException("Choose a valid prompt preset.");
        if (!"rounded".equals(frameStyle) && !"minimal".equals(frameStyle) &&
            !"heavy".equals(frameStyle) && !"dots".equals(frameStyle))
            throw new IOException("Choose a valid prompt frame.");
        int artIndex = findArt(artId);
        if (artIndex < 0) throw new IOException("Choose a built-in ASCII design.");

        File home = TermuxConstants.TERMUX_HOME_DIR;
        File config = new File(home, ".termux");
        ensureDirectory(config);
        backupOriginals(home, config);

        writeAtomically(new File(home, ".termux_user"), safeName + "\n");
        writeAsciiArt(config, artIndex);
        if (dashboard) {
            writeAtomically(new File(config, "motd.sh"), buildDashboardScript());
        } else {
            removeIfExists(new File(config, "motd.sh"));
        }

        String zshrcPath = new File(home, ".zshrc").isFile()
            ? readUtf8(new File(home, ".zshrc"), 1024 * 1024) : "";
        String[] prompt = buildPrompt(promptStyle, safeIcon);
        updateManagedBlock(new File(home, ".bashrc"), PROMPT_BEGIN, PROMPT_END,
            buildPromptBlockContent("# Managed terminal prompt and display name.", prompt[0]));
        boolean zshUsesPowerlevel = new File(home, ".p10k.zsh").isFile() &&
            (zshrcPath.contains(".p10k.zsh") || zshrcPath.contains("powerlevel10k"));
        String zshPromptBlock = buildPromptBlockContent(
            zshUsesPowerlevel ? "# Managed shell display name for Powerlevel10k." :
                "# Managed terminal prompt and display name.",
            zshUsesPowerlevel ? buildZshNameSetup() : prompt[1]);
        updateManagedBlock(new File(home, ".zshrc"), PROMPT_BEGIN, PROMPT_END, zshPromptBlock);

        String bashMotd = dashboard
            ? "[ -r \"$HOME/.termux/motd.sh\" ] && . \"$HOME/.termux/motd.sh\"\n" : "";

        // My-termux-zsh already sources ~/motd.sh; do not display two dashboards in that setup.
        String zshMotd = dashboard && !zshrcPath.contains("motd.sh") ? bashMotd : "";
        updateManagedBlock(new File(home, ".bashrc"), MOTD_BEGIN, MOTD_END, bashMotd);
        updateManagedBlock(new File(home, ".zshrc"), MOTD_BEGIN, MOTD_END, zshMotd);

        updatePowerlevelConfig(new File(home, ".p10k.zsh"), safeIcon, frameStyle);
    }

    /**
     * Remove only this app's marked prompt/MOTD blocks, preserving every unrelated
     * line in the user's .bashrc and .zshrc. Generated dashboard assets are kept in
     * the appearance backup and only the exact app-generated motd script is disabled.
     */
    public static void disableManagedPromptAndDashboard() throws IOException {
        File home = TermuxConstants.TERMUX_HOME_DIR;
        File bashrc = new File(home, ".bashrc");
        File zshrc = new File(home, ".zshrc");
        if (bashrc.isFile()) {
            updateManagedBlock(bashrc, PROMPT_BEGIN, PROMPT_END, "");
            updateManagedBlock(bashrc, MOTD_BEGIN, MOTD_END, "");
        }
        if (zshrc.isFile()) {
            updateManagedBlock(zshrc, PROMPT_BEGIN, PROMPT_END, "");
            updateManagedBlock(zshrc, MOTD_BEGIN, MOTD_END, "");
        }

        File motd = new File(new File(home, ".termux"), "motd.sh");
        if (motd.isFile() && readUtf8(motd, 1024 * 1024).equals(buildDashboardScript()))
            removeIfExists(motd);
    }

    public static void importAsciiArt(Context context, Uri uri) throws IOException {
        String art = readDocument(context, uri, MAX_ART_BYTES);
        if (art.trim().isEmpty()) throw new IOException("The selected ASCII-art file is empty.");
        if (art.indexOf('\0') >= 0 || art.indexOf('\u001b') >= 0)
            throw new IOException("ASCII art cannot contain terminal control or escape sequences.");
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < art.length(); i++) {
            char ch = art.charAt(i);
            if (ch == '\r') continue;
            if ((ch < 32 && ch != '\n' && ch != '\t') || ch == 127)
                throw new IOException("ASCII art contains unsupported control characters.");
            clean.append(ch);
        }
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(TermuxConstants.TERMUX_HOME_DIR, config);
        File artDirectory = new File(config, "ascii");
        ensureDirectory(artDirectory);
        writeAtomically(new File(artDirectory, "imported.txt"), clean.toString());
        writeAtomically(new File(config, "current_art.txt"), clean.toString());
    }

    public static void importColorScheme(Context context, Uri uri) throws IOException {
        String text = readDocument(context, uri, MAX_THEME_BYTES);
        String normalized = parseColorScheme(text);
        TerminalAppearanceManager.ensureOriginalBackup();
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(TermuxConstants.TERMUX_HOME_DIR, config);
        writeAtomically(new File(config, "colors.properties"), normalized);
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    public static void importWallpaper(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("Choose an image first.");
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(TermuxConstants.TERMUX_HOME_DIR, config);

        File raw = new File(config, ".background-source.tmp");
        File converted = new File(config, ".background-converted.tmp");
        removeIfExists(raw);
        removeIfExists(converted);
        long total = 0;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(raw, false)) {
            if (input == null) throw new IOException("Android could not read the selected image.");
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_BACKGROUND_BYTES)
                    throw new IOException("Image files larger than 24 MiB are not accepted.");
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        } catch (IOException error) {
            removeIfExists(raw);
            throw error;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(raw.getAbsolutePath(), bounds);
        if (bounds.outWidth < 1 || bounds.outHeight < 1 ||
            bounds.outWidth > 20000 || bounds.outHeight > 20000) {
            removeIfExists(raw);
            throw new IOException("The selected file is not a supported image or is too large.");
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / options.inSampleSize > 2048 ||
               bounds.outHeight / options.inSampleSize > 2048) {
            options.inSampleSize *= 2;
        }
        Bitmap bitmap = BitmapFactory.decodeFile(raw.getAbsolutePath(), options);
        if (bitmap == null) {
            removeIfExists(raw);
            throw new IOException("Could not decode the selected image.");
        }
        try (FileOutputStream output = new FileOutputStream(converted, false)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
                throw new IOException("Could not convert the wallpaper image.");
            output.getFD().sync();
        } finally {
            bitmap.recycle();
            removeIfExists(raw);
        }
        replaceAtomically(converted, new File(config, "background.jpeg"));
        removeIfExists(new File(config, "background-video.mp4"));
        TerminalWallpaperController.setWallpaperEnabled(context, true);
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    /**
     * Import a short, silent terminal wallpaper video. Frames are decoded at runtime so only
     * one frame is held in memory; the original clip is retained in app-private HOME storage.
     */
    public static void importWallpaperVideo(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("Choose a video first.");
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(TermuxConstants.TERMUX_HOME_DIR, config);

        File temporary = new File(config, ".background-video.importing");
        removeIfExists(temporary);
        long total = 0;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(temporary, false)) {
            if (input == null) throw new IOException("Android could not read the selected video.");
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_BACKGROUND_BYTES)
                    throw new IOException("Video files larger than 24 MiB are not accepted.");
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        } catch (IOException error) {
            removeIfExists(temporary);
            throw error;
        }

        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(temporary.getAbsolutePath());
            String durationValue = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long durationMs;
            try {
                durationMs = Long.parseLong(durationValue == null ? "" : durationValue);
            } catch (NumberFormatException error) {
                throw new IOException("The selected video has no readable duration.", error);
            }
            if (!isSupportedWallpaperVideoDuration(durationMs))
                throw new IOException("Choose a video between 0.1 and 10 seconds long.");
            Bitmap firstFrame = retriever.getFrameAtTime(0,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (firstFrame == null || firstFrame.getWidth() < 1 || firstFrame.getHeight() < 1)
                throw new IOException("The selected video could not be decoded.");
            firstFrame.recycle();
        } catch (IOException error) {
            removeIfExists(temporary);
            throw error;
        } catch (RuntimeException error) {
            removeIfExists(temporary);
            throw new IOException("The selected video format could not be decoded on this Android device.", error);
        } finally {
            try { retriever.release(); } catch (RuntimeException ignored) {}
        }

        replaceAtomically(temporary, new File(config, "background-video.mp4"));
        removeIfExists(new File(config, "background.jpeg"));
        TerminalWallpaperController.setWallpaperEnabled(context, true);
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    static boolean isSupportedWallpaperVideoDuration(long durationMs) {
        return durationMs >= 100L && durationMs <= MAX_BACKGROUND_VIDEO_DURATION_MS;
    }

    public static void restoreOriginals() throws IOException {
        File home = TermuxConstants.TERMUX_HOME_DIR;
        File config = new File(home, ".termux");
        File backup = new File(config, BACKUP);
        File manifest = new File(backup, "manifest.txt");
        if (!manifest.isFile()) return;
        Map<String, String> state = new LinkedHashMap<>();
        for (String line : readUtf8(manifest, 4096).split("\n")) {
            int split = line.indexOf('=');
            if (split > 0) state.put(line.substring(0, split), line.substring(split + 1));
        }
        Map<String, File> targets = getBackupTargets(home, config);
        for (Map.Entry<String, File> entry : targets.entrySet()) {
            File target = entry.getValue();
            if ("true".equals(state.get(entry.getKey()))) {
                File saved = new File(backup, entry.getKey());
                if (!saved.isFile()) throw new IOException("Original backup missing: " + entry.getKey());
                File temp = new File(target.getParentFile(), "." + target.getName() + ".restore.tmp");
                copyFile(saved, temp);
                replaceAtomically(temp, target);
            } else {
                removeIfExists(target);
            }
        }
        deleteTree(backup);
    }

    static String parseColorScheme(String text) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        if (text == null || text.length() > MAX_THEME_BYTES)
            throw new IOException("Color scheme file is too large.");
        for (String line : text.split("\n")) {
            String item = line.trim();
            if (item.isEmpty() || item.startsWith("#") || item.startsWith("!")) continue;
            int separator = item.indexOf('=');
            if (separator < 0) separator = item.indexOf(':');
            if (separator <= 0) continue;
            String key = item.substring(0, separator).trim().toLowerCase(java.util.Locale.US);
            String value = item.substring(separator + 1).trim();
            if (!isColorKey(key)) continue;
            if (!value.matches("#[0-9a-fA-F]{6}"))
                throw new IOException("Invalid color value for " + key + ".");
            if (values.put(key, value.toLowerCase(java.util.Locale.US)) != null)
                throw new IOException("Color scheme contains a duplicate key: " + key + ".");
        }
        StringBuilder normalized = new StringBuilder("# Imported Termux color scheme\n");
        for (String key : COLOR_KEYS) {
            String value = values.get(key);
            if (value == null) throw new IOException("Color scheme is missing " + key + ".");
            normalized.append(key).append(" = ").append(value).append('\n');
        }
        return normalized.toString();
    }

    static String validatePromptIcon(String value) throws IOException {
        String icon = value == null ? "" : value.trim();
        if (!("❯".equals(icon) || "➜".equals(icon) || "λ".equals(icon) ||
              "›".equals(icon) || "❮".equals(icon) || "▶".equals(icon) || "$".equals(icon)))
            throw new IOException("Choose one of the supported prompt icons.");
        return icon;
    }

    private static String buildBashNameSetup() {
        return "TERMUX_DISPLAY_NAME=\"$(cat \"$HOME/.termux_user\" 2>/dev/null)\"\n" +
            "[ -n \"$TERMUX_DISPLAY_NAME\" ] || TERMUX_DISPLAY_NAME=\"$(id -un 2>/dev/null)\"\n" +
            "export TERMUX_DISPLAY_NAME\n";
    }

    private static String buildZshNameSetup() {
        return "TERMUX_DISPLAY_NAME=\"$(cat \"$HOME/.termux_user\" 2>/dev/null)\"\n" +
            "[ -n \"$TERMUX_DISPLAY_NAME\" ] || TERMUX_DISPLAY_NAME=\"$(id -un 2>/dev/null)\"\n" +
            "export TERMUX_DISPLAY_NAME\nsetopt PROMPT_SUBST\n";
    }

    static String buildPromptBlockContent(String comment, String configuration) {
        return comment + "\n" + configuration + "\n";
    }

    static String[] buildPrompt(String style, String icon) {
        String bashSetup = buildBashNameSetup();
        String zshSetup = buildZshNameSetup();
        String name = "$" + "{TERMUX_DISPLAY_NAME}";
        if ("minimal".equals(style))
            return new String[] {
                bashSetup + "PS1='" + name + " " + icon + " '",
                zshSetup + "PROMPT='" + name + " " + icon + " '"
            };
        if ("compact".equals(style))
            return new String[] {
                bashSetup + "PS1='\\[\\e[38;5;39m\\]" + name + "\\[\\e[0m\\] \\W " + icon + " '",
                zshSetup + "PROMPT='%F{39}" + name + "%f %1~ " + icon + " '"
            };
        if ("powerline".equals(style))
            return new String[] {
                bashSetup + "PS1='\\[\\e[38;5;39m\\]" + name + "\\[\\e[0m\\] \\[\\e[38;5;82m\\]\\w\\[\\e[0m\\] " + icon + " '",
                zshSetup + "PROMPT='%F{39}" + name + "%f %F{82}%~%f " + icon + " '"
            };
        return new String[] {
            bashSetup + "PS1='\\[\\e[38;5;39m\\]" + name + "\\[\\e[0m\\]:\\w\\$ '",
            zshSetup + "PROMPT='%F{39}" + name + "%f:%~%# '"
        };
    }

    private static int findArt(String id) {
        for (int i = 0; i < ART_IDS.length; i++) if (ART_IDS[i].equals(id)) return i;
        return -1;
    }

    private static void writeAsciiArt(File config, int index) throws IOException {
        File artDirectory = new File(config, "ascii");
        ensureDirectory(artDirectory);
        writeAtomically(new File(artDirectory, ART_IDS[index] + ".txt"), ART[index]);
        writeAtomically(new File(config, "current_art.txt"), ART[index]);
    }

    static String buildDashboardScript() {
        return "#!/data/data/com.termux/files/usr/bin/sh\n" +
            "user=$(cat \"$HOME/.termux_user\" 2>/dev/null)\n" +
            "if [ -z \"$user\" ]; then user='Termux'; fi\n" +
            "user=$(printf '%s' \"$user\" | cut -c1-12)\n" +
            "model=$(getprop ro.product.model 2>/dev/null | cut -c1-8)\n" +
            "android=$(getprop ro.build.version.release 2>/dev/null | cut -c1-2)\n" +
            "kernel=$(uname -r 2>/dev/null | cut -c1-10)\n" +
            "uptime=$(awk '{printf \"%dh%dm\", $1/3600, ($1%3600)/60}' /proc/uptime 2>/dev/null)\n" +
            "battery=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)\n" +
            "if [ -n \"$battery\" ]; then battery=$(printf '%s%%' \"$battery\"); else battery='N/A'; fi\n" +
            "ram=$(awk '/MemTotal/ {t=$2} /MemAvailable/ {a=$2} END {if(t>0) printf \"%.0f/%.0fM\", (t-a)/1024, t/1024}' /proc/meminfo 2>/dev/null)\n" +
            "storage=$(df -h \"$HOME\" 2>/dev/null | awk 'NR==2 {print $3 \"/\" $2}' | cut -c1-12)\n" +
            "printf '\\n\\033[1;36m[ TERMUX ]\\033[0m %s\\n' \"$user\"\n" +
            "if [ -r \"$HOME/.termux/current_art.txt\" ]; then cat \"$HOME/.termux/current_art.txt\"; fi\n" +
            "printf '\\033[1;34mOS\\033[0m %s A%s\\n' \"$model\" \"$android\"\n" +
            "printf '\\033[1;34mK\\033[0m %s UP %s\\n' \"$kernel\" \"$uptime\"\n" +
            "printf '\\033[1;34mBAT\\033[0m %s RAM %s\\n' \"$battery\" \"$ram\"\n" +
            "printf '\\033[1;34mD\\033[0m %s\\n\\n' \"$storage\"\n";
    }

    private static void updatePowerlevelConfig(File file, String icon, String frame) throws IOException {
        if (!file.isFile()) return;
        String content = readUtf8(file, 1024 * 1024);
        String[] frames;
        if ("minimal".equals(frame)) frames = new String[] {"┌─", "├─", "└─"};
        else if ("heavy".equals(frame)) frames = new String[] {"┏━", "┣━", "┗━"};
        else if ("dots".equals(frame)) frames = new String[] {"┊ ", "┊ ", "╰─"};
        else frames = new String[] {"╭─", "├─", "╰─"};
        content = replaceLine(content, "POWERLEVEL9K_MULTILINE_FIRST_PROMPT_PREFIX=",
            "  typeset -g POWERLEVEL9K_MULTILINE_FIRST_PROMPT_PREFIX='%240F" + frames[0] + "'");
        content = replaceLine(content, "POWERLEVEL9K_MULTILINE_NEWLINE_PROMPT_PREFIX=",
            "  typeset -g POWERLEVEL9K_MULTILINE_NEWLINE_PROMPT_PREFIX='%240F" + frames[1] + "'");
        content = replaceLine(content, "POWERLEVEL9K_MULTILINE_LAST_PROMPT_PREFIX=",
            "  typeset -g POWERLEVEL9K_MULTILINE_LAST_PROMPT_PREFIX='%240F" + frames[2] + "'");
        content = replaceLine(content, "POWERLEVEL9K_PROMPT_CHAR_{OK,ERROR}_VIINS_CONTENT_EXPANSION=",
            "  typeset -g POWERLEVEL9K_PROMPT_CHAR_{OK,ERROR}_VIINS_CONTENT_EXPANSION='" + icon + "'");
        content = replaceLine(content, "POWERLEVEL9K_CONTEXT_DEFAULT_CONTENT_EXPANSION=",
            "  typeset -g POWERLEVEL9K_CONTEXT_DEFAULT_CONTENT_EXPANSION='" + "$" + "{TERMUX_DISPLAY_NAME}'");
        writeAtomically(file, content);
    }

    private static String replaceLine(String content, String marker, String replacement) {
        String[] lines = content.split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean replaced = false;
        for (String line : lines) {
            if (!replaced && line.contains(marker)) {
                out.append(replacement).append('\n');
                replaced = true;
            } else {
                out.append(line).append('\n');
            }
        }
        if (!replaced) out.append(replacement).append('\n');
        return out.toString();
    }

    private static void updateManagedBlock(File file, String begin, String end, String block)
        throws IOException {
        String current = file.isFile() ? readUtf8(file, 1024 * 1024) : "";
        StringBuilder output = new StringBuilder();
        boolean removing = false;
        boolean foundStart = false;
        boolean foundEnd = false;
        for (String line : current.split("\n", -1)) {
            if (begin.equals(line)) {
                if (removing || foundStart) throw new IOException("Duplicate configuration marker in " + file.getName());
                removing = true;
                foundStart = true;
                continue;
            }
            if (end.equals(line)) {
                if (!removing || foundEnd) throw new IOException("Invalid configuration marker in " + file.getName());
                removing = false;
                foundEnd = true;
                continue;
            }
            if (!removing) output.append(line).append('\n');
        }
        if (removing || foundStart != foundEnd)
            throw new IOException("Incomplete configuration marker in " + file.getName());
        if (!block.isEmpty()) {
            if (output.length() > 0 && output.charAt(output.length() - 1) != '\n') output.append('\n');
            output.append(begin).append('\n').append(block);
            if (!block.endsWith("\n")) output.append('\n');
            output.append(end).append('\n');
        }
        writeAtomically(file, output.toString());
    }

    private static boolean isColorKey(String key) {
        for (String item : COLOR_KEYS) if (item.equals(key)) return true;
        return false;
    }

    private static String readDocument(Context context, Uri uri, int limit) throws IOException {
        if (uri == null) throw new IOException("No file was selected.");
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("Android could not open the selected file.");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > limit) throw new IOException("Selected file exceeds the supported size limit.");
                output.write(buffer, 0, count);
            }
            return output.toString("UTF-8");
        }
    }

    private static Map<String, File> getBackupTargets(File home, File config) {
        Map<String, File> files = new LinkedHashMap<>();
        files.put("termux-user", new File(home, ".termux_user"));
        files.put("bashrc", new File(home, ".bashrc"));
        files.put("zshrc", new File(home, ".zshrc"));
        files.put("p10k", new File(home, ".p10k.zsh"));
        files.put("current-art", new File(config, "current_art.txt"));
        files.put("motd", new File(config, "motd.sh"));
        files.put("background", new File(config, "background.jpeg"));
        files.put("background-video", new File(config, "background-video.mp4"));
        return files;
    }

    private static void backupOriginals(File home, File config) throws IOException {
        File directory = new File(config, BACKUP);
        File manifest = new File(directory, "manifest.txt");
        if (manifest.isFile()) return;
        if (directory.exists()) throw new IOException("An incomplete terminal customization backup exists.");
        ensureDirectory(directory);
        StringBuilder state = new StringBuilder();
        for (Map.Entry<String, File> entry : getBackupTargets(home, config).entrySet()) {
            File original = entry.getValue();
            boolean exists = original.isFile();
            state.append(entry.getKey()).append('=').append(exists ? "true" : "false").append('\n');
            if (exists) copyFile(original, new File(directory, entry.getKey()));
        }
        writeAtomically(manifest, state.toString());
    }

    private static File getConfigDirectory() { return new File(TermuxConstants.TERMUX_HOME_DIR, ".termux"); }

    private static void ensureDirectory(File directory) throws IOException {
        if (!directory.exists() && !directory.mkdirs()) throw new IOException("Could not create " + directory.getName());
        if (!directory.isDirectory()) throw new IOException("A file blocks directory " + directory.getName());
    }

    private static void writeAtomically(File destination, String content) throws IOException {
        ensureDirectory(destination.getParentFile());
        File temporary = new File(destination.getParentFile(), "." + destination.getName() + ".custom.tmp");
        if (temporary.exists()) throw new IOException("A previous customization write needs inspection.");
        try (FileOutputStream output = new FileOutputStream(temporary, false)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        replaceAtomically(temporary, destination);
    }

    private static void replaceAtomically(File temporary, File destination) throws IOException {
        File backup = new File(destination.getParentFile(), "." + destination.getName() + ".custom.bak");
        if (backup.exists() && !backup.delete()) throw new IOException("Could not clear a stale replacement backup.");
        boolean hadOriginal = destination.exists();
        if (hadOriginal && !destination.renameTo(backup)) throw new IOException("Could not preserve " + destination.getName());
        if (!temporary.renameTo(destination)) {
            if (hadOriginal) backup.renameTo(destination);
            throw new IOException("Could not install " + destination.getName());
        }
        if (backup.exists()) backup.delete();
    }

    private static void copyFile(File source, File destination) throws IOException {
        ensureDirectory(destination.getParentFile());
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(destination, false)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.getFD().sync();
        }
    }

    private static String readUtf8(File file, int limit) throws IOException {
        if (file.length() > limit) throw new IOException("Configuration file exceeds safe size.");
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new IOException("File changed while being read.");
                offset += count;
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void removeIfExists(File file) throws IOException {
        if (file.exists() && !file.delete()) throw new IOException("Could not remove temporary file " + file.getName());
    }

    private static void deleteTree(File file) throws IOException {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IOException("Could not read backup folder.");
            for (File child : children) deleteTree(child);
        }
        if (!file.delete()) throw new IOException("Could not remove " + file.getName());
    }
}
