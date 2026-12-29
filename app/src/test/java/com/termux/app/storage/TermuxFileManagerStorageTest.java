package com.termux.app.storage;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;

public class TermuxFileManagerStorageTest {
    @Test
    public void createsListsRenamesAndDeletesWithinRoot() throws Exception {
        File root = Files.createTempDirectory("termux-file-manager").toFile();
        try {
            TermuxFileManagerStorage.createDirectory(root, root, "Projects");
            File projects = new File(root, "Projects");
            TermuxFileManagerStorage.createFile(root, projects, "readme.txt");
            Assert.assertEquals(1, TermuxFileManagerStorage.listChildren(root, projects).size());
            TermuxFileManagerStorage.rename(root, new File(projects, "readme.txt"), "notes.txt");
            Assert.assertTrue(new File(projects, "notes.txt").isFile());
            TermuxFileManagerStorage.delete(root, projects);
            Assert.assertFalse(projects.exists());
        } finally {
            root.delete();
        }
    }

    @Test
    public void textEditorReadsAndAtomicallyReplacesUtf8() throws Exception {
        File root = Files.createTempDirectory("termux-file-editor").toFile();
        try {
            File file = new File(root, "sample.txt");
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write("বাংলা".getBytes(StandardCharsets.UTF_8));
            }
            Assert.assertEquals("বাংলা", TermuxFileManagerStorage.readUtf8Text(root, file));
            TermuxFileManagerStorage.writeUtf8TextAtomically(root, file, "updated");
            Assert.assertEquals("updated", TermuxFileManagerStorage.readUtf8Text(root, file));
        } finally {
            for (File child : root.listFiles()) child.delete();
            root.delete();
        }
    }

    @Test
    public void rejectsParentTraversalOutsideRoot() throws Exception {
        File root = Files.createTempDirectory("termux-file-boundary").toFile();
        try {
            try {
                TermuxFileManagerStorage.requireSafe(root, new File(root, "../outside"));
                Assert.fail("Path traversal must be rejected.");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("outside") ||
                    expected.getMessage().contains("path traversal"));
            }
        } finally {
            root.delete();
        }
    }

    @Test
    public void folderCanBeSafelyExportedAsZip() throws Exception {
        File root = Files.createTempDirectory("termux-file-zip").toFile();
        try {
            File folder = new File(root, "Projects");
            Assert.assertTrue(folder.mkdir());
            File file = new File(folder, "hello.txt");
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write("Termux export".getBytes(StandardCharsets.UTF_8));
            }

            ByteArrayOutputStream archive = new ByteArrayOutputStream();
            TermuxFileManagerStorage.writeDirectoryZip(root, folder, archive);
            try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(archive.toByteArray()))) {
                ZipEntry entry = zip.getNextEntry();
                Assert.assertNotNull(entry);
                Assert.assertEquals("hello.txt", entry.getName());
                byte[] buffer = new byte[128];
                int count = zip.read(buffer);
                Assert.assertEquals("Termux export", new String(buffer, 0, count, StandardCharsets.UTF_8));
                Assert.assertNull(zip.getNextEntry());
            }
        } finally {
            for (File child : root.listFiles()) {
                if (child.isDirectory()) {
                    for (File nested : child.listFiles()) nested.delete();
                }
                child.delete();
            }
            root.delete();
        }
    }

    @Test
    public void copyAndMoveBetweenSeparateRoots() throws Exception {
        File sourceRoot = Files.createTempDirectory("termux-file-source").toFile();
        File destinationRoot = Files.createTempDirectory("termux-file-destination").toFile();
        try {
            File source = new File(sourceRoot, "backup.txt");
            try (FileOutputStream out = new FileOutputStream(source)) {
                out.write("backup".getBytes(StandardCharsets.UTF_8));
            }
            TermuxFileManagerStorage.copy(sourceRoot, source, destinationRoot, destinationRoot, true);
            Assert.assertFalse(source.exists());
            Assert.assertEquals("backup", TermuxFileManagerStorage.readUtf8Text(
                destinationRoot, new File(destinationRoot, "backup.txt")));
        } finally {
            for (File child : sourceRoot.listFiles()) child.delete();
            for (File child : destinationRoot.listFiles()) child.delete();
            sourceRoot.delete();
            destinationRoot.delete();
        }
    }

    @Test
    public void directoryCannotBeCopiedIntoItself() throws Exception {
        File root = Files.createTempDirectory("termux-file-self-copy").toFile();
        try {
            File source = new File(root, "Projects");
            Assert.assertTrue(source.mkdir());
            File item = new File(source, "readme.txt");
            try (FileOutputStream out = new FileOutputStream(item)) {
                out.write("keep".getBytes(StandardCharsets.UTF_8));
            }

            try {
                TermuxFileManagerStorage.copy(root, source, root, source, false);
                Assert.fail("Copying a folder into itself must be rejected.");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("itself"));
            }
            Assert.assertEquals(1, source.listFiles().length);
            Assert.assertEquals("keep", TermuxFileManagerStorage.readUtf8Text(root, item));
        } finally {
            deleteTestTree(root);
        }
    }

    @Test
    public void failedDirectoryCopyRemovesItsPartialDestination() throws Exception {
        File sourceRoot = Files.createTempDirectory("termux-file-copy-source").toFile();
        File destinationRoot = Files.createTempDirectory("termux-file-copy-destination").toFile();
        File outsideRoot = Files.createTempDirectory("termux-file-copy-outside").toFile();
        try {
            File source = new File(sourceRoot, "Project");
            Assert.assertTrue(source.mkdir());
            try (FileOutputStream out = new FileOutputStream(new File(source, "first.txt"))) {
                out.write("first".getBytes(StandardCharsets.UTF_8));
            }
            File outsideFile = new File(outsideRoot, "private.txt");
            try (FileOutputStream out = new FileOutputStream(outsideFile)) {
                out.write("outside".getBytes(StandardCharsets.UTF_8));
            }
            Files.createSymbolicLink(new File(source, "escape").toPath(), outsideFile.toPath());

            try {
                TermuxFileManagerStorage.copy(sourceRoot, source, destinationRoot, destinationRoot, false);
                Assert.fail("A symbolic link in a source tree must abort the copy.");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("Symbolic links") ||
                    expected.getMessage().contains("outside"));
            }

            Assert.assertFalse(new File(destinationRoot, "Project").exists());
            Assert.assertEquals("outside", new String(Files.readAllBytes(outsideFile.toPath()),
                StandardCharsets.UTF_8));
        } finally {
            deleteTestTree(sourceRoot);
            deleteTestTree(destinationRoot);
            deleteTestTree(outsideRoot);
        }
    }

    private static void deleteTestTree(File file) throws java.io.IOException {
        if (file == null || (!file.exists() && !Files.isSymbolicLink(file.toPath()))) return;
        if (file.isDirectory() && !Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTestTree(child);
        }
        Files.deleteIfExists(file.toPath());
    }

}
