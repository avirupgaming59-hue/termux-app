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
    public void flattensExistingRowsAndAddsPhoneTerminalKeys() throws Exception {
        String configured = "[[ESC, TAB, CTRL], [ALT, LEFT, RIGHT]]";
        ExtraKeysInfo info = new ExtraKeysInfo(TermuxTerminalExtraKeys.normalizeSingleToolbarRow(configured),
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(25, info.getMatrix()[0].length);
        Assert.assertEquals("ESC", info.getMatrix()[0][0].getKey());
        Assert.assertEquals("F12", info.getMatrix()[0][info.getMatrix()[0].length - 1].getKey());
    }

    @Test
    public void doesNotDuplicateExistingAdditionalKeys() throws Exception {
        String configured = "[[ESC, SHIFT, FN, F1]]";
        ExtraKeysInfo info = new ExtraKeysInfo(TermuxTerminalExtraKeys.normalizeSingleToolbarRow(configured),
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);

        Assert.assertEquals(1, info.getMatrix().length);
        Assert.assertEquals(20, info.getMatrix()[0].length);
    }
}
