package com.termux.app.storage;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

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
}
