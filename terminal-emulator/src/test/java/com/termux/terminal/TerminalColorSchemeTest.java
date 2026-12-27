package com.termux.terminal;

import org.junit.Test;

import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TerminalColorSchemeTest {

    @Test
    public void defaultPaletteDefinesNeonAnsiRgbAndSpecialColors() {
        TerminalColorScheme scheme = new TerminalColorScheme();
        int[] colors = scheme.mDefaultColors;

        assertEquals(TextStyle.NUM_INDEXED_COLORS, colors.length);
        assertEquals(0xff32e6ff, colors[TextStyle.COLOR_INDEX_FOREGROUND]);
        assertEquals(0xff080b18, colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        assertEquals(0xffff5de2, colors[TextStyle.COLOR_INDEX_CURSOR]);
        assertEquals(0xffff3864, colors[1]);
        assertEquals(0xff39ff88, colors[2]);
        assertEquals(0xff3d7bff, colors[4]);
        assertEquals(0xffc65cff, colors[5]);
        assertEquals(0xff32e6ff, colors[6]);
    }

    @Test
    public void allDefaultPaletteEntriesAreOpaqueAndInitialized() {
        int[] colors = new TerminalColorScheme().mDefaultColors;
        for (int index = 0; index < colors.length; index++) {
            assertEquals("Palette entry " + index + " must be opaque", 0xff000000, colors[index] & 0xff000000);
        }
    }

    @Test
    public void userColorPropertiesCanStillOverrideNeonDefaults() {
        TerminalColorScheme scheme = new TerminalColorScheme();
        Properties properties = new Properties();
        properties.setProperty("foreground", "#ff00ff");
        properties.setProperty("background", "#010203");
        properties.setProperty("color1", "#ff1234");

        scheme.updateWith(properties);

        assertEquals(0xffff00ff, scheme.mDefaultColors[TextStyle.COLOR_INDEX_FOREGROUND]);
        assertEquals(0xff010203, scheme.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        assertEquals(0xffff1234, scheme.mDefaultColors[1]);
    }

    @Test
    public void nativeTruecolorForegroundAndBackgroundRemainSupported() {
        int foreground = 0xff17eaff;
        int background = 0xff080b18;
        long style = TextStyle.encode(foreground, background, 0);

        assertEquals(foreground, TextStyle.decodeForeColor(style));
        assertEquals(background, TextStyle.decodeBackColor(style));
        assertTrue((style & (1L << 9)) != 0);
    }
}
