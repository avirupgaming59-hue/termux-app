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
            SdCardStorageManager.normalizeRelativePath("Termux" + (char) 92 + "home");
            Assert.fail("Backslash path must be rejected.");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("Invalid"));
        }
    }

    @Test
    public void shellQuoteEscapesSingleQuotes() {
        String expected = "'/storage/card/user'" + (char) 92 + "''s home'";
        Assert.assertEquals(expected, SdCardStorageManager.shellQuote("/storage/card/user's home"));
    }
}
