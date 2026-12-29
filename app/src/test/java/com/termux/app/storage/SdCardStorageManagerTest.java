package com.termux.app.storage;

import android.content.Intent;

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

    @Test
    public void readWriteGrantRequiresBothPersistablePermissions() throws Exception {
        int expected = Intent.FLAG_GRANT_READ_URI_PERMISSION |
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        Assert.assertEquals(expected, SdCardStorageManager.requireReadWriteGrantFlags(expected));
        Assert.assertEquals(expected, SdCardStorageManager.requireReadWriteGrantFlags(
            expected | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION));
    }

    @Test
    public void readOnlySdCardGrantIsRejected() throws Exception {
        try {
            SdCardStorageManager.requireReadWriteGrantFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Assert.fail("Read-only access must not activate a read/write workspace.");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("both read and write"));
        }
    }

    @Test
    public void writeOnlySdCardGrantIsRejected() throws Exception {
        try {
            SdCardStorageManager.requireReadWriteGrantFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            Assert.fail("Write-only access must not activate a read/write workspace.");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("both read and write"));
        }
    }

}
