package com.termux.app.terminal.io;

import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;

import org.junit.Assert;
import org.junit.Test;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalExtraKeysTest {

    @Test
    public void flattensRowsRemovesFunctionKeysAndKeepsAllDirectionalKeys() throws Exception {
        String configured = "[[ESC, TAB, CTRL, F1], [ALT, LEFT, DOWN, UP, RIGHT, F12]]";
        ExtraKeysInfo info = new ExtraKeysInfo(TermuxTerminalExtraKeys.normalizeSingleToolbarRow(configured),
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(8, info.getMatrix()[0].length);
        Assert.assertEquals("ESC", info.getMatrix()[0][0].getKey());
        Assert.assertEquals("ALT", info.getMatrix()[0][3].getKey());

        for (int i = 0; i < info.getMatrix()[0].length; i++) {
            Assert.assertFalse(info.getMatrix()[0][i].getKey().matches("(?i)F([1-9]|1[0-2])"));
        }
        Assert.assertEquals("LEFT", info.getMatrix()[0][4].getKey());
        Assert.assertEquals("DOWN", info.getMatrix()[0][5].getKey());
        Assert.assertEquals("UP", info.getMatrix()[0][6].getKey());
        Assert.assertEquals("RIGHT", info.getMatrix()[0][7].getKey());
    }

    @Test
    public void removesFunctionKeysFromObjectButtonsAndAddsMissingArrows() throws Exception {
        String configured = "[[ESC, SHIFT, FN, F1, {\"key\":\"F2\",\"display\":\"F2\"}]]";
        ExtraKeysInfo info = new ExtraKeysInfo(TermuxTerminalExtraKeys.normalizeSingleToolbarRow(configured),
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(7, info.getMatrix()[0].length);
        Assert.assertEquals("ESC", info.getMatrix()[0][0].getKey());
        Assert.assertEquals("SHIFT", info.getMatrix()[0][1].getKey());
        Assert.assertEquals("FN", info.getMatrix()[0][2].getKey());
        Assert.assertEquals("LEFT", info.getMatrix()[0][3].getKey());
        Assert.assertEquals("DOWN", info.getMatrix()[0][4].getKey());
        Assert.assertEquals("UP", info.getMatrix()[0][5].getKey());
        Assert.assertEquals("RIGHT", info.getMatrix()[0][6].getKey());
    }
}