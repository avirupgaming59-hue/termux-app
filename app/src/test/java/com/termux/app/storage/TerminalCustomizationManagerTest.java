package com.termux.app.storage;

import org.junit.Assert;
import org.junit.Test;

public class TerminalCustomizationManagerTest {
    @Test
    public void wallpaperVideoDurationIsBoundedForMobilePlayback() {
        Assert.assertFalse(TerminalCustomizationManager.isSupportedWallpaperVideoDuration(99L));
        Assert.assertTrue(TerminalCustomizationManager.isSupportedWallpaperVideoDuration(100L));
        Assert.assertTrue(TerminalCustomizationManager.isSupportedWallpaperVideoDuration(1000L));
        Assert.assertTrue(TerminalCustomizationManager.isSupportedWallpaperVideoDuration(10000L));
        Assert.assertFalse(TerminalCustomizationManager.isSupportedWallpaperVideoDuration(10001L));
    }

    @Test
    public void acceptsAllRequiredTermuxColorKeys() throws Exception {
        StringBuilder scheme = new StringBuilder("# Test theme\n");
        String[] keys = {
            "background", "foreground", "cursor",
            "color0", "color1", "color2", "color3", "color4", "color5", "color6", "color7",
            "color8", "color9", "color10", "color11", "color12", "color13", "color14", "color15"
        };
        for (int i = 0; i < keys.length; i++)
            scheme.append(keys[i]).append(": #").append(String.format(java.util.Locale.US, "%06x", i + 1)).append('\n');
        String normalized = TerminalCustomizationManager.parseColorScheme(scheme.toString());
        for (String key : keys) Assert.assertTrue(normalized.contains(key + " = #"));
    }

    @Test
    public void rejectsIncompleteOrInvalidColorSchemes() throws Exception {
        try {
            TerminalCustomizationManager.parseColorScheme("background = #000000\nforeground = #ffffff\n");
            Assert.fail("A partial color scheme must not be installed.");
        } catch (java.io.IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("missing"));
        }

        StringBuilder invalid = new StringBuilder();
        for (String key : new String[] {
            "background", "foreground", "cursor",
            "color0", "color1", "color2", "color3", "color4", "color5", "color6", "color7",
            "color8", "color9", "color10", "color11", "color12", "color13", "color14", "color15"
        }) invalid.append(key).append(" = not-a-color\n");
        try {
            TerminalCustomizationManager.parseColorScheme(invalid.toString());
            Assert.fail("Invalid color values must be rejected.");
        } catch (java.io.IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("Invalid color"));
        }
    }

    @Test
    public void managedPromptBlockUsesRealNewlines() {
        String block = TerminalCustomizationManager.buildPromptBlockContent(
            "# Managed prompt", "TERMUX_DISPLAY_NAME=PRIME");
        Assert.assertEquals("# Managed prompt\nTERMUX_DISPLAY_NAME=PRIME\n", block);
        Assert.assertFalse(block.contains("\\n"));
    }

    @Test
    public void dashboardUsesCompactRowsForNarrowTerminalViews() {
        String script = TerminalCustomizationManager.buildDashboardScript();
        Assert.assertTrue(script.contains("[ TERMUX ]"));
        Assert.assertTrue(script.contains("RAM"));
        Assert.assertTrue(script.contains("BAT"));
        Assert.assertFalse(script.contains("BATTERY"));
        Assert.assertFalse(script.contains("STORAGE"));
    }

    @Test
    public void customDisplayNameAppearsInEverySupportedShellPromptPreset() {
        for (String style : new String[] {"classic", "minimal", "compact", "powerline"}) {
            String[] prompt = TerminalCustomizationManager.buildPrompt(style, "❯");
            Assert.assertTrue(prompt[0].contains("${TERMUX_DISPLAY_NAME}"));
            Assert.assertTrue(prompt[1].contains("${TERMUX_DISPLAY_NAME}"));
            Assert.assertTrue(prompt[0].contains(".termux_user"));
            Assert.assertTrue(prompt[1].contains(".termux_user"));
        }
    }

    @Test
    public void displayNameAllowsUnicodeButRejectsPromptControlSequences() throws Exception {
        Assert.assertEquals("অভিরূপ", TerminalAppearanceManager.validateDisplayName("অভিরূপ"));
        Assert.assertEquals("", TerminalAppearanceManager.validateDisplayName(""));
        try {
            TerminalAppearanceManager.validateDisplayName("%n");
            Assert.fail("Prompt format codes must not be accepted in a display name.");
        } catch (java.io.IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("prompt-format"));
        }
        try {
            TerminalAppearanceManager.validateDisplayName("bad" + ((char) 10) + "name");
            Assert.fail("Line breaks must not be accepted in a display name.");
        } catch (java.io.IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("control"));
        }
    }

    @Test
    public void hasSelectableAsciiPresetsAndOnlySafePromptSymbols() throws Exception {
        Assert.assertEquals(10, TerminalCustomizationManager.getAsciiNames().length);
        Assert.assertEquals(10, TerminalCustomizationManager.getAsciiIds().length);
        Assert.assertEquals("λ", TerminalCustomizationManager.validatePromptIcon("λ"));
        try {
            TerminalCustomizationManager.validatePromptIcon("x; rm -rf");
            Assert.fail("Arbitrary prompt input must not be accepted.");
        } catch (java.io.IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("supported"));
        }
    }
}
