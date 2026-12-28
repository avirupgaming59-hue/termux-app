package com.termux.app;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class ArchivePathValidatorTest {
    @Test
    public void acceptsNestedRelativeEntry() throws IOException {
        File root = Files.createTempDirectory("termux-staging").toFile();
        try {
            File target = ArchivePathValidator.resolveSafeTarget(root, "share/termux/file.txt");
            Assert.assertTrue(target.getPath().startsWith(root.getCanonicalPath() + File.separator));
            Assert.assertTrue(target.getPath().endsWith("share" + File.separator + "termux" + File.separator + "file.txt"));
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    public void rejectsParentDirectoryTraversal() throws IOException {
        File root = Files.createTempDirectory("termux-staging").toFile();
        try {
            Assert.assertThrows(IOException.class,
                () -> ArchivePathValidator.resolveSafeTarget(root, "../../outside.txt"));
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    public void rejectsAbsolutePath() throws IOException {
        File root = Files.createTempDirectory("termux-staging").toFile();
        try {
            File outside = new File(root.getParentFile(), "outside.txt");
            Assert.assertThrows(IOException.class,
                () -> ArchivePathValidator.resolveSafeTarget(root, outside.getAbsolutePath()));
        } finally {
            deleteRecursively(root);
        }
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
