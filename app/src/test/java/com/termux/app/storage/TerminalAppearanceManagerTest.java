package com.termux.app.storage;

import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
public class TerminalAppearanceManagerTest {
    @Test
    public void builtInThemesAreUniqueAndHaveMatchingNames() {
        String[] ids = TerminalAppearanceManager.getThemeIds();
        String[] names = TerminalAppearanceManager.getThemeNames();
        Assert.assertEquals(10, ids.length);
        Assert.assertEquals(ids.length, names.length);
        for (int i = 0; i < ids.length; i++) {
            Assert.assertNotNull(ids[i]);
            Assert.assertFalse(ids[i].isEmpty());
            for (int j = i + 1; j < ids.length; j++) Assert.assertNotEquals(ids[i], ids[j]);
        }
    }

    @Test
    public void updatesManagedPropertiesAndPreservesOtherSettings() {
        String original = "# user comment\nfullscreen = true\nterminal-cursor-style = block\nextra-keys = [[ESC, TAB]]\n";
        Map<String, String> updates = new LinkedHashMap<>();
        updates.put("terminal-cursor-style", "bar");
        updates.put("terminal-cursor-blink-rate", "500");
        String merged = TerminalAppearanceManager.mergeProperties(original, updates);
        Assert.assertTrue(merged.contains("# user comment"));
        Assert.assertTrue(merged.contains("fullscreen = true"));
        Assert.assertTrue(merged.contains("terminal-cursor-style = bar"));
        Assert.assertTrue(merged.contains("terminal-cursor-blink-rate = 500"));
        Assert.assertFalse(merged.contains("terminal-cursor-style = block"));
        Assert.assertEquals(1, occurrences(merged, "terminal-cursor-style ="));
    }

    @Test
    public void allAppearanceKeyLayoutsUseOneScrollableRow() throws Exception {
        String[] layouts = {"single", "compact", "navigation", "balanced"};
        for (String layout : layouts) {
            com.termux.shared.termux.extrakeys.ExtraKeysInfo info =
                new com.termux.shared.termux.extrakeys.ExtraKeysInfo(
                    TerminalAppearanceManager.extraKeys(layout), "default",
                    com.termux.shared.termux.extrakeys.ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            Assert.assertEquals(layout, 1, info.getMatrix().length);
        }
        Assert.assertTrue(TerminalAppearanceManager.extraKeys("single").contains("F12"));
    }

    @Test
    public void balancedToolbarHasExactlyEightReadableKeysInOneRow() throws Exception {
        String layout = TerminalAppearanceManager.extraKeys("balanced");
        com.termux.shared.termux.extrakeys.ExtraKeysInfo info =
            new com.termux.shared.termux.extrakeys.ExtraKeysInfo(
                layout, "default",
                com.termux.shared.termux.extrakeys.ExtraKeysConstants.CONTROL_CHARS_ALIASES);

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(8, info.getMatrix()[0].length);
        String[] labels = {"ESC", "CTRL", "ALT", "−", "HOME", "↑", "↓", "END"};
        for (int i = 0; i < labels.length; i++)
            Assert.assertEquals(labels[i], info.getMatrix()[0][i].getDisplay());
    }

    @Test
    public void wallpaperDimPercentIsClamped() {
        Assert.assertEquals(0, TerminalWallpaperController.clampDimPercent(-5));
        Assert.assertEquals(60, TerminalWallpaperController.clampDimPercent(60));
        Assert.assertEquals(80, TerminalWallpaperController.clampDimPercent(120));
    }

    @Test
    public void rejectsLineBreaksInCustomName() throws Exception {
        Assert.assertEquals("Avirup", TerminalAppearanceManager.validateDisplayName(" Avirup "));
        try {
            TerminalAppearanceManager.validateDisplayName("name\ninjected");
            Assert.fail("Line breaks must not be accepted.");
        } catch (java.io.IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("line breaks") ||
                expected.getMessage().contains("40 characters"));
        }
    }

    private int occurrences(String value, String target) {
        int count = 0, offset = 0;
        while ((offset = value.indexOf(target, offset)) >= 0) {
            count++;
            offset += target.length();
        }
        return count;
    }
}
