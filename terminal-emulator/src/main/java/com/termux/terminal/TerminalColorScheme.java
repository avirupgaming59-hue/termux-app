package com.termux.terminal;

import java.util.Map;
import java.util.Properties;

/**
 * Color scheme for a terminal with default colors, which may be overridden (and then reset) from the shell using
 * Operating System Control (OSC) sequences.
 *
 * @see TerminalColors
 */
public final class TerminalColorScheme {

    /** http://upload.wikimedia.org/wikipedia/en/1/15/Xterm_256color_chart.svg, but with blue color brighter. */
    private static final int[] DEFAULT_COLORSCHEME = createDefaultColorScheme();

    /**
     * Built-in NEON FUSION palette.
     *
     * The 16 ANSI colors are vivid neon colors, followed by a full 6x6x6 RGB
     * cube and a cool-tinted grayscale ramp for xterm 256-color compatibility.
     * The three special entries define the default foreground, background and
     * cursor. Truecolor (24-bit RGB) SGR sequences remain handled by the
     * terminal emulator independently of this indexed palette.
     */
    private static int[] createDefaultColorScheme() {
        int[] colors = new int[TextStyle.NUM_INDEXED_COLORS];
        int[] ansi = {
            0xff101528, // black / deep midnight
            0xffff3864, // neon red
            0xff39ff88, // neon green
            0xfff9f871, // neon yellow
            0xff3d7bff, // electric blue
            0xffc65cff, // neon purple
            0xff32e6ff, // neon cyan
            0xffeaf7ff, // bright foreground white
            0xff526080, // muted midnight blue
            0xffff5c8a, // bright neon red-pink
            0xff6bffb0, // bright neon green
            0xffffff73, // bright neon yellow
            0xff66a3ff, // bright electric blue
            0xffe58bff, // bright neon purple-pink
            0xff74f7ff, // bright neon cyan
            0xffffffff  // pure white highlight
        };
        System.arraycopy(ansi, 0, colors, 0, ansi.length);

        // Full indexed RGB cube (indices 16..231).
        // Higher channel levels keep the palette bright while retaining useful
        // darker shades for terminal syntax highlighting and UI output.
        int[] levels = {0, 48, 104, 164, 216, 255};
        int index = 16;
        for (int red : levels) {
            for (int green : levels) {
                for (int blue : levels) {
                    colors[index++] = 0xff000000 | (red << 16) | (green << 8) | blue;
                }
            }
        }

        // Cool blue-violet grayscale ramp (indices 232..255).
        for (int step = 0; step < 24; step++) {
            int value = 8 + step * 10;
            int red = value * 86 / 100;
            int green = value * 94 / 100;
            int blue = Math.min(255, value + 18);
            colors[index++] = 0xff000000 | (red << 16) | (green << 8) | blue;
        }

        if (index != 256) {
            throw new IllegalStateException("NEON FUSION palette must define exactly 256 indexed colors");
        }

        colors[TextStyle.COLOR_INDEX_FOREGROUND] = 0xff32e6ff;
        colors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xff080b18;
        colors[TextStyle.COLOR_INDEX_CURSOR] = 0xffff5de2;
        return colors;
    }

    public final int[] mDefaultColors = new int[TextStyle.NUM_INDEXED_COLORS];

    public TerminalColorScheme() {
        reset();
    }

    private void reset() {
        System.arraycopy(DEFAULT_COLORSCHEME, 0, mDefaultColors, 0, TextStyle.NUM_INDEXED_COLORS);
    }

    public void updateWith(Properties props) {
        reset();
        boolean cursorPropExists = false;
        for (Map.Entry<Object, Object> entries : props.entrySet()) {
            String key = (String) entries.getKey();
            String value = (String) entries.getValue();
            int colorIndex;

            if (key.equals("foreground")) {
                colorIndex = TextStyle.COLOR_INDEX_FOREGROUND;
            } else if (key.equals("background")) {
                colorIndex = TextStyle.COLOR_INDEX_BACKGROUND;
            } else if (key.equals("cursor")) {
                colorIndex = TextStyle.COLOR_INDEX_CURSOR;
                cursorPropExists = true;
            } else if (key.startsWith("color")) {
                try {
                    colorIndex = Integer.parseInt(key.substring(5));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid property: '" + key + "'");
                }
            } else {
                throw new IllegalArgumentException("Invalid property: '" + key + "'");
            }

            int colorValue = TerminalColors.parse(value);
            if (colorValue == 0)
                throw new IllegalArgumentException("Property '" + key + "' has invalid color: '" + value + "'");

            mDefaultColors[colorIndex] = colorValue;
        }

        if (!cursorPropExists)
            setCursorColorForBackground();
    }

    /**
     * If the "cursor" color is not set by user, we need to decide on the appropriate color that will
     * be visible on the current terminal background. White will not be visible on light backgrounds
     * and black won't be visible on dark backgrounds. So we find the perceived brightness of the
     * background color and if its below the threshold (too dark), we use white cursor and if its
     * above (too bright), we use black cursor.
     */
    public void setCursorColorForBackground() {
        int backgroundColor = mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND];
        int brightness = TerminalColors.getPerceivedBrightnessOfColor(backgroundColor);
        if (brightness > 0) {
            if (brightness < 130)
                mDefaultColors[TextStyle.COLOR_INDEX_CURSOR] = 0xffffffff;
            else
                mDefaultColors[TextStyle.COLOR_INDEX_CURSOR] = 0xff000000;
        }
    }

}
