package com.termux.app.api.file;

import com.termux.app.api.file.FileReceiverActivity;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class FileReceiverActivityTest {

    @Test
    public void testIsSharedTextAnUrl() {
        List<String> validUrls = new ArrayList<>();
        validUrls.add("http://example.com");
        validUrls.add("https://example.com");
        validUrls.add("https://example.com/path/parameter=foo");
        validUrls.add("magnet:?xt=urn:btih:d540fc48eb12f2833163eed6421d449dd8f1ce1f&dn=Ubuntu+desktop+19.04+%2864bit%29&tr=udp%3A%2F%2Ftracker.openbittorrent.com%3A80&tr=udp%3A%2F%2Ftracker.publicbt.com%3A80&tr=udp%3A%2F%2Ftracker.ccc.de%3A80");
        for (String url : validUrls) {
            Assert.assertTrue(FileReceiverActivity.isSharedTextAnUrl(url));
        }

        List<String> invalidUrls = new ArrayList<>();
        invalidUrls.add("a test with example.com");
        invalidUrls.add("");
        invalidUrls.add(null);
        for (String url : invalidUrls) {
            Assert.assertFalse(FileReceiverActivity.isSharedTextAnUrl(url));
        }
    }


    @Test
    public void receivedAttachmentCannotEscapeDownloadsDirectory() throws Exception {
        java.io.File root = java.nio.file.Files.createTempDirectory("termux-received").toFile();
        try {
            for (String unsafe : new String[] {"../.bashrc", "nested/file.txt", "..\\\\private"}) {
                try {
                    FileReceiverActivity.createUniqueReceivedFile(root, unsafe);
                    Assert.fail("Path-like attachment names must be rejected: " + unsafe);
                } catch (java.io.IOException expected) {
                    Assert.assertTrue(expected.getMessage().contains("file name") ||
                        expected.getMessage().contains("path"));
                }
            }
        } finally {
            root.delete();
        }
    }

    @Test
    public void receivedAttachmentDoesNotOverwriteExistingFile() throws Exception {
        java.io.File root = java.nio.file.Files.createTempDirectory("termux-received-duplicate").toFile();
        try {
            java.io.File original = new java.io.File(root, "report.txt");
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(original)) {
                output.write("keep".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            java.io.File received = FileReceiverActivity.createUniqueReceivedFile(root, "report.txt");
            Assert.assertEquals("report (1).txt", received.getName());
            Assert.assertTrue(received.isFile());
            Assert.assertEquals("keep", new String(java.nio.file.Files.readAllBytes(original.toPath()),
                java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            for (java.io.File child : root.listFiles()) child.delete();
            root.delete();
        }
    }

    @Test
    public void receivedAttachmentRejectsExistingSymbolicLink() throws Exception {
        java.io.File root = java.nio.file.Files.createTempDirectory("termux-received-link").toFile();
        java.io.File outside = java.nio.file.Files.createTempFile("termux-received-outside", ".txt").toFile();
        try {
            java.nio.file.Files.createSymbolicLink(new java.io.File(root, "report.txt").toPath(),
                outside.toPath());
            try {
                FileReceiverActivity.createUniqueReceivedFile(root, "report.txt");
                Assert.fail("A symbolic-link destination must not be followed.");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("symbolic") || expected.getMessage().contains("escapes"));
            }
        } finally {
            java.nio.file.Files.deleteIfExists(new java.io.File(root, "report.txt").toPath());
            root.delete();
            outside.delete();
        }
    }

}
