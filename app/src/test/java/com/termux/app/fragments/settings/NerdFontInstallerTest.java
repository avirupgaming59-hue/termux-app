package com.termux.app.fragments.settings;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NerdFontInstallerTest {

    @Test
    public void acceptsOnlyFontArchivesWithinTheMobileStorageLimit() {
        assertTrue(NerdFontInstaller.isSafeArchiveSize(32L * 1024L * 1024L));
        assertTrue(NerdFontInstaller.isSafeArchiveSize(128L * 1024L * 1024L));
        assertFalse(NerdFontInstaller.isSafeArchiveSize(128L * 1024L * 1024L + 1L));
        assertFalse(NerdFontInstaller.isSafeArchiveSize(620005730L));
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
        assertEquals(0, NerdFontInstaller.fontPriority("FiraCodeNerdFontMono-Regular.otf"));
        assertEquals(1, NerdFontInstaller.fontPriority("FiraCodeNerdFontMono-Bold.ttf"));
        assertEquals(Integer.MAX_VALUE, NerdFontInstaller.fontPriority("FiraCodeNerdFont-Regular.ttf"));
        assertEquals(Integer.MAX_VALUE, NerdFontInstaller.fontPriority("README.txt"));
    }

    @Test
    public void acceptsPinnedRawGithubTtfAndOtfUrlsOnly() {
        assertTrue(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/ofl/jetbrainsmono/JetBrainsMono[wght].ttf"));
        assertTrue(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/JetBrains/JetBrainsMono/cd5227bd1f61dff3bbd6c814ceaf7ffd95e947d9/fonts/JetBrainsMono-Regular.otf"));
        assertTrue(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/githubnext/monaspace/f31794b6e9e65698a062262e2f826f679dcb7070/fonts/Frozen%20Fonts/Neon.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com.evil.invalid/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/font.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/ofl/../evil.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "http://raw.githubusercontent.com/google/fonts/main/font.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl("https://example.com/font.ttf"));
        assertFalse(NerdFontInstaller.isTrustedRawFontUrl(
            "https://raw.githubusercontent.com/google/fonts/main/font.woff2"));
    }

    @Test
    public void additionalFontUrlsMustMatchPinnedSourceRepositoryAndCommit() {
        String googleCommit = "d50d12f162efc7bde4ce60f64b03949c56c9f317";
        String developerCommit = "cd5227bd1f61dff3bbd6c814ceaf7ffd95e947d9";
        String[] developerRepositories = {"JetBrains/JetBrainsMono"};
        String[] developerCommits = {developerCommit};

        assertTrue(NerdFontInstaller.isTrustedFontSourceCommitForTest(
            "Google Fonts", "google/fonts", googleCommit, googleCommit,
            developerRepositories, developerCommits));
        assertTrue(NerdFontInstaller.isTrustedFontSourceCommitForTest(
            "Developer Fonts", "JetBrains/JetBrainsMono", developerCommit, googleCommit,
            developerRepositories, developerCommits));
        assertFalse(NerdFontInstaller.isTrustedFontSourceCommitForTest(
            "Google Fonts", "attacker/fonts", googleCommit, googleCommit,
            developerRepositories, developerCommits));
        assertFalse(NerdFontInstaller.isTrustedFontSourceCommitForTest(
            "Developer Fonts", "JetBrains/JetBrainsMono", googleCommit, googleCommit,
            developerRepositories, developerCommits));
    }

    @Test
    public void rejectsUntrustedNerdFontArchiveUrls() {
        assertTrue(NerdFontInstaller.isTrustedNerdFontArchiveUrl(
            "https://github.com/ryanoasis/nerd-fonts/releases/download/v3.4.0/FiraCode.zip"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveUrl(
            "http://github.com/ryanoasis/nerd-fonts/releases/download/v3.4.0/FiraCode.zip"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveUrl(
            "https://github.com.evil.invalid/ryanoasis/nerd-fonts/releases/download/v3.4.0/FiraCode.zip"));
    }

    @Test
    public void releaseArchiveRedirectsAreRestrictedToExactGithubHosts() {
        assertTrue(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl(
            "https://github.com/ryanoasis/nerd-fonts/releases/download/v3.4.0/FiraCode.zip"));
        assertTrue(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl(
            "https://release-assets.githubusercontent.com/release/file.zip?token=temporary"));
        assertTrue(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl(
            "https://objects.githubusercontent.com/release/file.zip?token=temporary"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl("https://attacker.githubusercontent.com/file.zip"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl("http://release-assets.githubusercontent.com/file.zip"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl("https://release-assets.githubusercontent.com.evil.invalid/file.zip"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl("https://user@release-assets.githubusercontent.com/file.zip"));
        assertFalse(NerdFontInstaller.isTrustedNerdFontArchiveRedirectUrl("https://release-assets.githubusercontent.com:8443/file.zip"));
    }

    @Test
    public void advancedProtectionAllowsOnlyOfficialSha256NerdArchives() {
        NerdFontInstaller.FontAsset nerd = new NerdFontInstaller.FontAsset(
            "FiraCode.zip", "Fira Code",
            "https://github.com/ryanoasis/nerd-fonts/releases/download/v3.4.0/FiraCode.zip",
            1200L, "sha256:" + repeat('a', 64));
        NerdFontInstaller.FontAsset google = new NerdFontInstaller.FontAsset(
            "FiraCode.ttf", "Fira Code", "Google Fonts", "FiraCode.ttf",
            "https://raw.githubusercontent.com/google/fonts/d50d12f162efc7bde4ce60f64b03949c56c9f317/ofl/firacode/FiraCode.ttf",
            1200L, repeat('a', 40), "git-blob-sha1", false);
        assertTrue(NerdFontInstaller.isAllowedUnderAdvancedProtection(nerd));
        assertFalse(NerdFontInstaller.isAllowedUnderAdvancedProtection(google));
    }

    @Test
    public void validatesOpenTypeAndTrueTypeStructureNotJustFourByteMagic() throws IOException {
        File ttf = createValidSfntFile("prime-test-ttf-", 0x00010000, false);
        File otf = createValidSfntFile("prime-test-otf-", 0x4f54544f, true);
        File invalid = createInvalidFontFile();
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

    @Test
    public void rejectsSfntTablesThatPointOutsideTheFile() throws IOException {
        File malformed = createValidSfntFile("prime-test-malformed-", 0x00010000, false);
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(malformed, "rw")) {
            file.seek(12L + 8L);
            file.writeInt(0x7fffffff);
        }
        try {
            assertFalse(NerdFontInstaller.isValidFont(malformed));
        } finally {
            malformed.delete();
        }
    }

    private File createInvalidFontFile() throws IOException {
        File file = File.createTempFile("prime-test-invalid-", ".ttf");
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(new byte[] {0x00, 0x01, 0x00, 0x00});
            output.write(new byte[32]);
        }
        return file;
    }

    private File createValidSfntFile(String prefix, int signature, boolean cff) throws IOException {
        Map<String, byte[]> tables = new LinkedHashMap<>();
        byte[] head = new byte[54];
        byte[] hhea = new byte[36];
        hhea[35] = 1;
        byte[] maxp = new byte[6];
        maxp[5] = 1;
        byte[] hmtx = new byte[] {0, 100, 0, 0};
        byte[] cmap = new byte[16];
        cmap[3] = 1;
        cmap[11] = 12;
        cmap[13] = 4;
        cmap[15] = 4;
        byte[] name = new byte[] {
            0, 0, 0, 1, 0, 18, // version 0, one record, string storage starts after the record
            0, 3, 0, 1, 4, 9, 0, 1, 0, 4, 0, 0, // platform, encoding, language, name id, length, offset
            'T', 'e', 'r', 'm'
        };
        byte[] os2 = new byte[10];
        byte[] post = new byte[16];

        tables.put("head", head);
        tables.put("hhea", hhea);
        tables.put("maxp", maxp);
        tables.put("hmtx", hmtx);
        tables.put("cmap", cmap);
        tables.put("name", name);
        tables.put("OS/2", os2);
        tables.put("post", post);
        if (cff) {
            tables.put("CFF ", new byte[] {1, 0, 4, 4});
        } else {
            tables.put("glyf", new byte[0]);
            tables.put("loca", new byte[4]);
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(signature);
        output.writeShort(tables.size());
        output.writeShort(0);
        output.writeShort(0);
        output.writeShort(0);
        int offset = 12 + tables.size() * 16;
        for (Map.Entry<String, byte[]> table : tables.entrySet()) {
            output.write(table.getKey().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            output.writeInt(0);
            output.writeInt(offset);
            output.writeInt(table.getValue().length);
            offset += table.getValue().length;
        }
        for (byte[] table : tables.values()) output.write(table);
        output.flush();

        File file = File.createTempFile(prefix, ".font");
        try (FileOutputStream fileOutput = new FileOutputStream(file)) {
            fileOutput.write(bytes.toByteArray());
        }
        return file;
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }
}
