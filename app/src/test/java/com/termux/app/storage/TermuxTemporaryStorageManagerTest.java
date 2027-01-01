package com.termux.app.storage;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TermuxTemporaryStorageManagerTest {

    @Test
    public void recognizesOnlyAppOwnedFontInstallerTemporaryFiles() {
        assertTrue(TermuxTemporaryStorageManager.isManagedFontCacheFileName(
            "prime-font-550e8400-e29b-41d4-a716-446655440000.zip"));
        assertTrue(TermuxTemporaryStorageManager.isManagedFontCacheFileName(
            "prime-font-550e8400-e29b-41d4-a716-446655440000.font"));
        assertTrue(TermuxTemporaryStorageManager.isManagedFontCacheFileName(
            "prime-nerd-font-123456789.tmp"));
        assertTrue(TermuxTemporaryStorageManager.isManagedFontCacheFileName(
            "prime-font-stage-123456789.tmp"));

        assertFalse(TermuxTemporaryStorageManager.isManagedFontCacheFileName("opencode.tar.gz"));
        assertFalse(TermuxTemporaryStorageManager.isManagedFontCacheFileName("darkfly.zip"));
        assertFalse(TermuxTemporaryStorageManager.isManagedFontCacheFileName("prime-font-backup.zip"));
        assertFalse(TermuxTemporaryStorageManager.isManagedFontCacheFileName(
            "prime-font-550e8400-e29b-41d4-a716-446655440000.apk"));
        assertFalse(TermuxTemporaryStorageManager.isManagedFontCacheFileName(null));
    }
}
