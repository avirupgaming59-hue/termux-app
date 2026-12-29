package com.termux.app.terminal.io;

import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;

import org.junit.Assert;
import org.junit.Test;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalExtraKeysTest {

    private static ExtraKeysInfo parse(String configured) throws Exception {
        return new ExtraKeysInfo(TermuxTerminalExtraKeys.normalizeSingleToolbarRow(configured),
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
    }

    @Test
    public void includesAllFourteenStandardTermuxKeysInOneRow() throws Exception {
        ExtraKeysInfo info = parse("[[ESC, TAB, CTRL, F1], [ALT, LEFT, DOWN, UP, RIGHT, F12]]");

        String[] expected = {
            "ESC", "/", "-", "HOME", "UP", "END", "PGUP",
            "TAB", "CTRL", "ALT", "LEFT", "DOWN", "RIGHT", "PGDN"
        };
        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(expected.length, info.getMatrix()[0].length);
        for (int i = 0; i < expected.length; i++) {
            Assert.assertEquals(expected[i], info.getMatrix()[0][i].getKey());
        }
        Assert.assertEquals("|", info.getMatrix()[0][2].getPopup().getKey());

        for (int i = 0; i < info.getMatrix()[0].length; i++) {
            Assert.assertFalse(info.getMatrix()[0][i].getKey().matches("(?i)F([1-9]|1[0-2])"));
        }
    }

    @Test
    public void preservesCustomKeysAfterStandardKeysAndRemovesFunctionKeyObjects() throws Exception {
        ExtraKeysInfo info = parse("[[ESC, SHIFT, FN, F1, {\"key\":\"F2\",\"display\":\"F2\"}]]");

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(16, info.getMatrix()[0].length);
        Assert.assertEquals("ESC", info.getMatrix()[0][0].getKey());
        Assert.assertEquals("PGDN", info.getMatrix()[0][13].getKey());
        Assert.assertEquals("SHIFT", info.getMatrix()[0][14].getKey());
        Assert.assertEquals("FN", info.getMatrix()[0][15].getKey());
    }

    @Test
    public void recognizesAliasesAndDoesNotDuplicateDefaultKeys() throws Exception {
        ExtraKeysInfo info = parse("[['ESCAPE', 'CONTROL', 'LT', 'DN', 'PAGEUP', 'PAGEDOWN', '/', '-']]");

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(14, info.getMatrix()[0].length);
        Assert.assertEquals("ESC", info.getMatrix()[0][0].getKey());
        Assert.assertEquals("CTRL", info.getMatrix()[0][8].getKey());
        Assert.assertEquals("LEFT", info.getMatrix()[0][10].getKey());
        Assert.assertEquals("DOWN", info.getMatrix()[0][11].getKey());
    }
}