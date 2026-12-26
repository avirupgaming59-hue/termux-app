package com.termux.app.fragments.settings;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NerdFontInstallerTest {

    @Test
    public void acceptsLargeOfficialFontArchivesWithinTheStreamingLimit() {
        assertTrue(NerdFontInstaller.isSafeArchiveSize(620005730L));
        assertTrue(NerdFontInstaller.isSafeArchiveSize(700L * 1024L * 1024L));
        assertFalse(NerdFontInstaller.isSafeArchiveSize(700L * 1024L * 1024L + 1L));
        assertFalse(NerdFontInstaller.isSafeArchiveSize(0L));
        assertFalse(NerdFontInstaller.isSafeArchiveSize(-1L));
    }

    @Test
    public void onlyOfficialFontFamilyZipArchivesAreListed() {
        assertTrue(NerdFontInstaller.isFontFamilyArchive("FiraCode.zip"));
        assertTrue(NerdFontInstaller.isFontFamilyArchive("0xProto.zip"));
        assertFalse(NerdFontInstaller.isFontFamilyArchive("FiraCode.tar.xz"));
        assertFalse(NerdFontInstaller.isFontFamilyArchive("FontPatcher.zip"));
        assertFalse(NerdFontInstaller.isFontFamilyArchive("NerdFontsSymbolsOnly.zip"));
        assertFalse(NerdFontInstaller.isFontFamilyArchive("../FiraCode.zip"));
    }

    @Test
    public void onlyMonospacedNerdFontsCanBeSelectedForTerminalUse() {
        assertEquals(0, NerdFontInstaller.fontPriority("FiraCodeNerdFontMono-Regular.ttf"));
        assertEquals(1, NerdFontInstaller.fontPriority("FiraCodeNerdFontMono-Bold.ttf"));
        assertEquals(Integer.MAX_VALUE, NerdFontInstaller.fontPriority("FiraCodeNerdFont-Regular.ttf"));
        assertEquals(Integer.MAX_VALUE, NerdFontInstaller.fontPriority("README.txt"));
    }

    @Test
    public void acceptsOnlyPinnedRawGithubFontUrls() {
        assertTrue(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/ofl/jetbrainsmono/JetBrainsMono[wght].ttf"));
        assertTrue(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/JetBrains/JetBrainsMono/cd5227bd1f61dff3bbd6c814ceaf7ffd95e947d9/fonts/JetBrainsMono-Regular.ttf"));
        assertTrue(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/githubnext/monaspace/f31794b6e9e65698a062262e2f826f679dcb7070/fonts/Frozen%20Fonts/Neon.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com.evil.invalid/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/font.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/ofl/../evil.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "http://raw.githubusercontent.com/google/fonts/main/font.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "https://example.com/font.ttf"));
    }

    @Test
    public void validatesSupportedTrueTypeAndOpenTypeSignatures() throws IOException {
        File ttf = createFontFile("prime-test-ttf-", new byte[] {0x00, 0x01, 0x00, 0x00});
        File otf = createFontFile("prime-test-otf-", new byte[] {0x4f, 0x54, 0x54, 0x4f});
        File invalid = createFontFile("prime-test-invalid-", new byte[] {0x00, 0x00, 0x00, 0x00});
        try {
            assertTrue(NerdFontInstaller.isValidFont(ttf));
            assertTrue(NerdFontInstaller.isValidFont(otf));
            assertFalse(NerdFontInstaller.isValidFont(invalid));
        } finally {
            ttf.delete();
            otf.delete();
            invalid.delete();
        }
    }

    private File createFontFile(String prefix, byte[] signature) throws IOException {
        File file = File.createTempFile(prefix, ".ttf");
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(signature);
            output.write(new byte[16]);
        }
        return file;
    }

}
