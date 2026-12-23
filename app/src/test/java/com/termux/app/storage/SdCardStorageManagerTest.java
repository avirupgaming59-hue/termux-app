package com.termux.app.storage;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.IOException;

public class SdCardStorageManagerTest {

    @Test
    public void normalizeRelativePathKeepsNormalComponents() throws Exception {
        Assert.assertEquals("Termux" + File.separator + "home",
            SdCardStorageManager.normalizeRelativePath("Termux/home"));
    }

    @Test
    public void normalizeRelativePathRejectsParentTraversal() {
        try {
            SdCardStorageManager.normalizeRelativePath("Termux/../private");
            Assert.fail("Parent traversal must be rejected.");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("unsafe"));
        }
    }

    @Test
    public void normalizeRelativePathRejectsAbsolutePath() {
        try {
            SdCardStorageManager.normalizeRelativePath("/storage/card");
            Assert.fail("Absolute path must be rejected.");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("Invalid"));
        }
    }

    @Test
    public void normalizeRelativePathRejectsBackslash() {
        try {
            SdCardStorageManager.normalizeRelativePath("Termux\\\\home");
            Assert.fail("Backslash path must be rejected.");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("Invalid"));
        }
    }

    @Test
    public void shellQuoteEscapesSingleQuotes() {
        Assert.assertEquals("'/storage/card/user'\\''s home'",
            SdCardStorageManager.shellQuote("/storage/card/user's home"));
    }
}
