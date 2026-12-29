package com.termux.app.storage;

import android.content.Context;
import android.net.Uri;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** GUI-managed terminal themes, font import and welcome-banner settings. */
public final class TerminalAppearanceManager {
    private static final String BEGIN = "# BEGIN TERMUX APP APPEARANCE";
    private static final String END = "# END TERMUX APP APPEARANCE";
    private static final String BACKUP = "appearance-originals";
    private static final long MAX_FONT_BYTES = 32L * 1024L * 1024L;

    private static final String[] IDS = {
        "tokyo-night", "dracula", "nord", "gruvbox-dark", "catppuccin-mocha",
        "solarized-dark", "monokai", "one-dark", "matrix", "rose-pine"
    };
    private static final String[] NAMES = {
        "Tokyo Night", "Dracula", "Nord", "Gruvbox Dark", "Catppuccin Mocha",
        "Solarized Dark", "Monokai", "One Dark", "Matrix", "Rose Pine"
    };

    private TerminalAppearanceManager() {}

    public static String[] getThemeIds() { return IDS.clone(); }
    public static String[] getThemeNames() { return NAMES.clone(); }

    /** Establish the original appearance backup before any independent color import. */
    public static void ensureOriginalBackup() throws IOException {
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(config);
    }

    public static void apply(String theme, String cursor, boolean blink,
                             String keys, String keyStyle, String displayName,
                             String banner) throws IOException {
        int selected = -1;
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(theme)) selected = i;
        if (selected < 0) throw new IOException("Unknown color theme.");
        if (!"block".equals(cursor) && !"bar".equals(cursor) && !"underline".equals(cursor))
            throw new IOException("Invalid cursor style.");
        if (!"compact-eight".equals(keys) && !"single".equals(keys) &&
            !"balanced".equals(keys) && !"compact".equals(keys) &&
            !"developer".equals(keys) && !"navigation".equals(keys))
            throw new IOException("Invalid extra-key layout.");
        if (!"default".equals(keyStyle) && !"arrows-only".equals(keyStyle) &&
            !"arrows-all".equals(keyStyle) && !"all".equals(keyStyle) && !"none".equals(keyStyle) &&
            !"compact-toolbar".equals(keyStyle))
            throw new IOException("Invalid extra-key style.");
        String safeName = validateDisplayName(displayName);
        if (!"box".equals(banner) && !"minimal".equals(banner) && !"cyber".equals(banner))
            throw new IOException("Invalid welcome-banner style.");

        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(config);
        writeAtomically(new File(config, "colors.properties"), buildColors(selected));

        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("terminal-cursor-style", cursor);
        properties.put("terminal-cursor-blink-rate", blink ? "500" : "0");
        properties.put("extra-keys-style", keyStyle);
        properties.put("extra-keys", extraKeys(keys));
        File propertiesFile = new File(config, "termux.properties");
        String original = propertiesFile.isFile() ? readUtf8(propertiesFile, 1024 * 1024) : "";
        writeAtomically(propertiesFile, mergeProperties(original, properties));

        writeBanner(config, safeName, banner);
        installHooks();
    }

    /** Readable system font files exposed by Android's standard font partitions. */
    public static List<File> getSystemFontFiles() {
        File[] roots = {
            new File("/system/fonts"),
            new File("/product/fonts"),
            new File("/system_ext/fonts"),
            new File("/vendor/fonts")
        };
        List<File> fonts = new ArrayList<>();
        for (File root : roots) {
            File[] entries = root.listFiles();
            if (entries == null) continue;
            for (File entry : entries) {
                if (!entry.isFile() || !entry.canRead() || entry.length() < 12 ||
                    entry.length() > MAX_FONT_BYTES) continue;
                String name = entry.getName().toLowerCase(java.util.Locale.US);
                if (name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc"))
                    fonts.add(entry);
            }
        }
        Collections.sort(fonts, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        return fonts;
    }

    /** Copy a system font into ~/.termux/font.ttf after validating its path, size and signature. */
    public static void importSystemFont(File source) throws IOException {
        if (source == null || !source.isFile() || !source.canRead() ||
            source.length() < 12 || source.length() > MAX_FONT_BYTES)
            throw new IOException("The selected system font is unavailable or too large.");
        String path = source.getCanonicalPath();
        boolean allowed = path.startsWith("/system/fonts/") ||
            path.startsWith("/product/fonts/") ||
            path.startsWith("/system_ext/fonts/") ||
            path.startsWith("/vendor/fonts/");
        if (!allowed) throw new IOException("Only Android system font files can be selected here.");

        byte[] header = new byte[4];
        try (FileInputStream input = new FileInputStream(source)) {
            if (input.read(header) != 4 || !validFontHeader(header))
                throw new IOException("The selected file is not a supported TTF, OTF or TTC font.");
        }
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(config);
        File temporary = new File(config, ".font-system-importing");
        if (temporary.exists() && !temporary.delete())
            throw new IOException("A previous system font import could not be cleared.");
        copyFile(source, temporary);
        replaceAtomically(temporary, new File(config, "font.ttf"));
    }

    public static void importFont(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("No font file was selected.");
        File config = getConfigDirectory();
        ensureDirectory(config);
        backupOriginals(config);
        File temporary = new File(config, ".font.ttf.importing");
        if (temporary.exists() && !temporary.delete())
            throw new IOException("A previous font import could not be cleared.");

        byte[] header = new byte[4];
        int headerLength = 0;
        long total = 0;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(temporary, false)) {
            if (input == null) throw new IOException("Android could not open the font file.");
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_FONT_BYTES) throw new IOException("Font size limit is 32 MiB.");
                if (headerLength < 4) {
                    int take = Math.min(count, 4 - headerLength);
                    System.arraycopy(buffer, 0, header, headerLength, take);
                    headerLength += take;
                }
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        } catch (IOException e) {
            if (temporary.exists()) temporary.delete();
            throw e;
        }

        if (headerLength != 4 || !validFontHeader(header)) {
            temporary.delete();
            throw new IOException("Choose a valid TTF, OTF or TTC font.");
        }
        replaceAtomically(temporary, new File(config, "font.ttf"));
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    public static void restoreOriginalAppearance() throws IOException {
        File config = getConfigDirectory();
        File backup = new File(config, BACKUP);
        File manifest = new File(backup, "manifest.txt");
        if (!manifest.isFile()) return;

        Map<String, String> state = new LinkedHashMap<>();
        for (String line : readUtf8(manifest, 4096).split("\n")) {
            int separator = line.indexOf('=');
            if (separator > 0) state.put(line.substring(0, separator), line.substring(separator + 1));
        }

        for (String name : new String[] {"colors.properties", "termux.properties", "font.ttf"}) {
            File target = new File(config, name);
            if ("true".equals(state.get(name))) {
                File original = new File(backup, name);
                if (!original.isFile()) throw new IOException("Missing saved original: " + name);
                File temporary = new File(config, "." + name + ".restore.tmp");
                copyFile(original, temporary);
                replaceAtomically(temporary, target);
            } else if (target.exists() && !target.delete()) {
                throw new IOException("Could not remove generated file: " + name);
            }
        }
        removeHooks();
        File banner = new File(config, "appearance.sh");
        if (banner.exists() && !banner.delete()) throw new IOException("Could not remove the generated banner.");
        deleteTree(backup);
    }

    static String mergeProperties(String original, Map<String, String> updates) {
        Map<String, Boolean> written = new LinkedHashMap<>();
        for (String key : updates.keySet()) written.put(key, false);
        StringBuilder result = new StringBuilder();
        for (String line : (original == null ? "" : original).split("\n", -1)) {
            String trim = line.trim();
            if (!trim.startsWith("#")) {
                int equals = trim.indexOf('=');
                if (equals > 0) {
                    String key = trim.substring(0, equals).trim();
                    if (updates.containsKey(key)) {
                        if (!Boolean.TRUE.equals(written.get(key))) {
                            result.append(key).append(" = ").append(updates.get(key)).append('\n');
                            written.put(key, true);
                        }
                        continue;
                    }
                }
            }
            result.append(line).append('\n');
        }
        for (Map.Entry<String, String> item : updates.entrySet()) {
            if (!Boolean.TRUE.equals(written.get(item.getKey())))
                result.append(item.getKey()).append(" = ").append(item.getValue()).append('\n');
        }
        return result.toString();
    }

    static String validateDisplayName(String value) throws IOException {
        String name = value == null ? "" : value.trim();
        if (name.length() > 40)
            throw new IOException("Name must be 40 characters or fewer.");
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            // Keep Unicode names (including Bengali), but do not allow shell prompt injection.
            if (Character.isISOControl(ch))
                throw new IOException("Name cannot contain line breaks or other control characters.");
            if (ch == '%' || ch == 92)
                throw new IOException("Name cannot contain backslashes or prompt-format codes.");
        }
        return name;
    }

    private static String buildColors(int theme) {
        String[][] palettes = {
            {"#1a1b26","#c0caf5","#c0caf5","#15161e","#f7768e","#9ece6a","#e0af68","#7aa2f7","#bb9af7","#7dcfff","#a9b1d6","#414868","#f7768e","#9ece6a","#e0af68","#7aa2f7","#bb9af7","#7dcfff","#c0caf5"},
            {"#282a36","#f8f8f2","#f8f8f2","#21222c","#ff5555","#50fa7b","#f1fa8c","#bd93f9","#ff79c6","#8be9fd","#f8f8f2","#6272a4","#ff6e6e","#69ff94","#ffffa5","#d6acff","#ff92df","#a4ffff","#ffffff"},
            {"#2e3440","#d8dee9","#d8dee9","#3b4252","#bf616a","#a3be8c","#ebcb8b","#81a1c1","#b48ead","#88c0d0","#e5e9f0","#4c566a","#bf616a","#a3be8c","#ebcb8b","#81a1c1","#b48ead","#8fbcbb","#eceff4"},
            {"#282828","#ebdbb2","#ebdbb2","#282828","#cc241d","#98971a","#d79921","#458588","#b16286","#689d6a","#a89984","#928374","#fb4934","#b8bb26","#fabd2f","#83a598","#d3869b","#8ec07c","#ebdbb2"},
            {"#1e1e2e","#cdd6f4","#f5e0dc","#45475a","#f38ba8","#a6e3a1","#f9e2af","#89b4fa","#f5c2e7","#94e2d5","#bac2de","#585b70","#f38ba8","#a6e3a1","#f9e2af","#89b4fa","#f5c2e7","#94e2d5","#a6adc8"},
            {"#002b36","#839496","#93a1a1","#073642","#dc322f","#859900","#b58900","#268bd2","#d33682","#2aa198","#eee8d5","#586e75","#cb4b16","#586e75","#657b83","#839496","#6c71c4","#93a1a1","#fdf6e3"},
            {"#272822","#f8f8f2","#f8f8f2","#272822","#f92672","#a6e22e","#f4bf75","#66d9ef","#ae81ff","#a1efe4","#f8f8f2","#75715e","#f92672","#a6e22e","#f4bf75","#66d9ef","#ae81ff","#a1efe4","#f9f8f5"},
            {"#282c34","#abb2bf","#61afef","#1e2127","#e06c75","#98c379","#e5c07b","#61afef","#c678dd","#56b6c2","#abb2bf","#5c6370","#e06c75","#98c379","#e5c07b","#61afef","#c678dd","#56b6c2","#ffffff"},
            {"#050805","#9cff9c","#00ff66","#071307","#ff5555","#00ff66","#d7ff00","#44ffcc","#77ff77","#00ccaa","#b8ffb8","#315b31","#ff7777","#55ff88","#eaff55","#66ffff","#aaffaa","#66ffcc","#eaffea"},
            {"#191724","#e0def4","#c4a7e7","#26233a","#eb6f92","#31748f","#f6c177","#9ccfd8","#c4a7e7","#ebbcba","#e0def4","#6e6a86","#eb6f92","#31748f","#f6c177","#9ccfd8","#c4a7e7","#ebbcba","#f2e9e1"}
        };
        String[] keys = {"background","foreground","cursor","color0","color1","color2","color3","color4","color5","color6","color7","color8","color9","color10","color11","color12","color13","color14","color15"};
        StringBuilder out = new StringBuilder("# Generated by Terminal Appearance settings.\n");
        for (int i = 0; i < keys.length; i++)
            out.append(keys[i]).append(" = ").append(palettes[theme][i]).append('\n');
        return out.toString();
    }

    static String extraKeys(String layout) {
        if ("compact-eight".equals(layout))
            return "[[ESC, CTRL, ALT, {key: '-', popup: '|'}, HOME, UP, DOWN, END]]";
        if ("balanced".equals(layout))
            return "[[ESC, TAB, CTRL, ALT, SHIFT, FN, HOME, UP, END, PGUP], [LEFT, DOWN, RIGHT, PGDN, INS, DEL, BKSP, PASTE, KEYBOARD, DRAWER]]";
        if ("compact".equals(layout))
            return "[[ESC, TAB, CTRL, ALT, LEFT, DOWN, UP, RIGHT, KEYBOARD]]";
        if ("navigation".equals(layout))
            return "[[HOME, UP, END, PGUP, LEFT, DOWN, RIGHT, PGDN, INS, DEL, BKSP, TAB, ESC, CTRL, ALT, SHIFT, FN, PASTE, KEYBOARD, DRAWER]]";
        return "[[ESC, TAB, CTRL, ALT, SHIFT, FN, HOME, UP, END, PGUP, LEFT, DOWN, RIGHT, PGDN, INS, DEL, BKSP, PASTE, KEYBOARD, DRAWER, SCROLL, F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12]]";
    }

    /**
     * Apply the requested eight-button single-row toolbar once during upgrade.
     * The previous properties file is preserved; every unrelated setting remains unchanged.
     */
    public static void applyCompactEightKeyToolbarDefault() throws IOException {
        File config = getConfigDirectory();
        ensureDirectory(config);
        File propertiesFile = new File(config, "termux.properties");
        File backupFile = new File(config, "termux.properties.before-compact-eight-toolbar");
        if (propertiesFile.isFile() && !backupFile.exists())
            copyFile(propertiesFile, backupFile);

        String original = propertiesFile.isFile()
            ? readUtf8(propertiesFile, 1024 * 1024) : "";
        Map<String, String> updates = new LinkedHashMap<>();
        updates.put("extra-keys", extraKeys("compact-eight"));
        updates.put("extra-keys-style", "compact-toolbar");
        writeAtomically(propertiesFile, mergeProperties(original, updates));
    }

    /** Restore only an app-generated Neon palette, leaving manually edited colors untouched. */
    public static void restoreOriginalNeonPaletteIfActive() throws IOException {
        File config = getConfigDirectory();
        File colors = new File(config, "colors.properties");
        if (!colors.isFile() || !readUtf8(colors, 1024 * 1024).equals(buildColors(8))) return;

        File backup = new File(config, BACKUP);
        File manifest = new File(backup, "manifest.txt");
        if (!manifest.isFile()) {
            if (!colors.delete()) throw new IOException("Could not remove the generated Neon color palette.");
            return;
        }
        Map<String, String> state = new LinkedHashMap<>();
        for (String line : readUtf8(manifest, 4096).split("\\n")) {
            int split = line.indexOf('=');
            if (split > 0) state.put(line.substring(0, split), line.substring(split + 1));
        }
        if ("true".equals(state.get("colors.properties"))) {
            File original = new File(backup, "colors.properties");
            if (!original.isFile()) throw new IOException("The original terminal color backup is missing.");
            File temporary = new File(config, ".colors.properties.stock.tmp");
            copyFile(original, temporary);
            replaceAtomically(temporary, colors);
        } else if (colors.exists() && !colors.delete()) {
            throw new IOException("Could not restore the stock Termux color defaults.");
        }
    }

    /** Remove only the app-generated welcome banner hook, preserving all unrelated shell config. */
    public static void disableGeneratedWelcomeBanner() throws IOException {
        File config = getConfigDirectory();
        File banner = new File(config, "appearance.sh");
        if (!banner.isFile()) return;
        String content = readUtf8(banner, 1024 * 1024);
        if (!content.startsWith("# Generated by Terminal Appearance settings.")) return;
        removeHooks();
        if (!banner.delete()) throw new IOException("Could not disable the generated terminal banner.");
    }

    /**
     * Migrate only the exact full-width key row generated by the previous app version.
     * User-customized extra-key layouts are left untouched.
     */
    public static boolean migrateLegacyFullKeysToBalanced() throws IOException {
        File propertiesFile = new File(getConfigDirectory(), "termux.properties");
        if (!propertiesFile.isFile()) return false;

        String original = readUtf8(propertiesFile, 1024 * 1024);
        String legacy = "extra-keys = " + extraKeys("single");
        String balanced = "extra-keys = " + extraKeys("balanced");
        String[] lines = original.split("\\n", -1);
        StringBuilder updated = new StringBuilder();
        boolean changed = false;

        for (int i = 0; i < lines.length; i++) {
            if (i == lines.length - 1 && lines[i].isEmpty()) break;
            String line = lines[i];
            if (line.trim().equals(legacy)) {
                updated.append(balanced);
                changed = true;
            } else {
                updated.append(line);
            }
            if (i < lines.length - 1) updated.append((char) 10);
        }

        if (changed) writeAtomically(propertiesFile, updated.toString());
        return changed;
    }

    private static void writeBanner(File config, String name, String style) throws IOException {
        String label = name.isEmpty() ? "Termux" : name;
        StringBuilder script = new StringBuilder("# Generated by Terminal Appearance settings.\n");
        if ("minimal".equals(style)) {
            script.append("printf '\\n\\033[1;36m• %s\\033[0m\\n' ").append(shellQuote(label)).append('\n');
        } else if ("cyber".equals(style)) {
            script.append("printf '\\n\\033[1;32m[ TERMUX // READY ]\\033[0m\\n'\n");
            script.append("printf '\\033[1;32muser: %s\\033[0m\\n' ").append(shellQuote(label)).append('\n');
        } else {
            script.append("printf '\\n\\033[1;36m╭─ TERMUX ────────────────────╮\\033[0m\\n'\n");
            script.append("printf '\\033[1;36m│\\033[0m  %s\\n' ").append(shellQuote(label)).append('\n');
            script.append("printf '\\033[1;36m╰────────────────────────────╯\\033[0m\\n'\n");
        }
        writeAtomically(new File(config, "appearance.sh"), script.toString());
    }

    private static void installHooks() throws IOException {
        File home = TermuxConstants.TERMUX_HOME_DIR;
        if (!home.isDirectory() && !home.mkdirs()) throw new IOException("Termux HOME is unavailable.");
        String block = BEGIN + "\n[ -r \"$HOME/.termux/appearance.sh\" ] && . \"$HOME/.termux/appearance.sh\"\n" + END + "\n";
        for (String filename : new String[] {".bashrc", ".zshrc"}) {
            File file = new File(home, filename);
            String old = file.isFile() ? readUtf8(file, 1024 * 1024) : "";
            String clean = removeMarkedBlock(old);
            if (old.contains(BEGIN) && clean.equals(old)) throw new IOException("An incomplete appearance marker exists in " + filename);
            String merged = clean + (clean.isEmpty() || clean.endsWith("\n") ? "" : "\n") + block;
            writeAtomically(file, merged);
        }
    }

    private static void removeHooks() throws IOException {
        File home = TermuxConstants.TERMUX_HOME_DIR;
        for (String filename : new String[] {".bashrc", ".zshrc"}) {
            File file = new File(home, filename);
            if (!file.isFile()) continue;
            String old = readUtf8(file, 1024 * 1024);
            String clean = removeMarkedBlock(old);
            if (old.contains(BEGIN) && clean.equals(old)) throw new IOException("An incomplete appearance marker exists in " + filename);
            if (!old.equals(clean)) writeAtomically(file, clean);
        }
    }

    private static String removeMarkedBlock(String value) {
        StringBuilder out = new StringBuilder();
        boolean removing = false;
        for (String line : value.split("\n", -1)) {
            if (BEGIN.equals(line)) { if (removing) return value; removing = true; continue; }
            if (END.equals(line)) { if (!removing) return value; removing = false; continue; }
            if (!removing) out.append(line).append('\n');
        }
        return removing ? value : out.toString();
    }

    private static void backupOriginals(File config) throws IOException {
        File directory = new File(config, BACKUP);
        File manifest = new File(directory, "manifest.txt");
        if (manifest.isFile()) return;
        if (directory.exists()) throw new IOException("An incomplete appearance backup exists.");
        ensureDirectory(directory);
        StringBuilder state = new StringBuilder();
        for (String name : new String[] {"colors.properties","termux.properties","font.ttf"}) {
            File source = new File(config, name);
            boolean existed = source.isFile();
            state.append(name).append('=').append(existed ? "true" : "false").append('\n');
            if (existed) copyFile(source, new File(directory, name));
        }
        writeAtomically(manifest, state.toString());
    }

    private static boolean validFontHeader(byte[] b) {
        return (b[0] == 0 && b[1] == 1 && b[2] == 0 && b[3] == 0) ||
            (b[0] == 'O' && b[1] == 'T' && b[2] == 'T' && b[3] == 'O') ||
            (b[0] == 't' && b[1] == 't' && b[2] == 'c' && b[3] == 'f');
    }

    private static String shellQuote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    private static File getConfigDirectory() { return new File(TermuxConstants.TERMUX_HOME_DIR, ".termux"); }

    private static void ensureDirectory(File directory) throws IOException {
        if (!directory.exists() && !directory.mkdirs()) throw new IOException("Could not create " + directory.getName());
        if (!directory.isDirectory()) throw new IOException("A file blocks directory " + directory.getName());
    }

    private static String readUtf8(File file, int limit) throws IOException {
        if (file.length() > limit) throw new IOException("Configuration file exceeds safe editing size.");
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

    private static void writeAtomically(File destination, String content) throws IOException {
        ensureDirectory(destination.getParentFile());
        File temp = new File(destination.getParentFile(), "." + destination.getName() + ".appearance.tmp");
        File backup = new File(destination.getParentFile(), "." + destination.getName() + ".appearance.bak");
        if (temp.exists() || backup.exists()) throw new IOException("A previous appearance write needs inspection.");
        try (FileOutputStream output = new FileOutputStream(temp, false)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        replaceAtomically(temp, destination);
    }

    private static void replaceAtomically(File temp, File destination) throws IOException {
        File backup = new File(destination.getParentFile(), "." + destination.getName() + ".appearance.bak");
        boolean hadOriginal = destination.exists();
        if (backup.exists() && !backup.delete()) throw new IOException("Cannot clear stale backup file.");
        if (hadOriginal && !destination.renameTo(backup)) throw new IOException("Could not preserve the previous file.");
        if (!temp.renameTo(destination)) {
            if (hadOriginal) backup.renameTo(destination);
            temp.delete();
            throw new IOException("Could not install the replacement file.");
        }
        if (backup.exists()) backup.delete();
    }

    private static void copyFile(File source, File target) throws IOException {
        ensureDirectory(target.getParentFile());
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(target, false)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.getFD().sync();
        }
    }

    private static void deleteTree(File file) throws IOException {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IOException("Could not read appearance backup folder.");
            for (File child : children) deleteTree(child);
        }
        if (!file.delete()) throw new IOException("Could not delete " + file.getName());
    }
}
