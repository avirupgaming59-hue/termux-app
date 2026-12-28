package com.termux.app;

import java.io.File;
import java.io.IOException;

/** Resolves archive entry paths under a private staging root, rejecting traversal. */
public final class ArchivePathValidator {
    private ArchivePathValidator() {}

    public static File resolveSafeTarget(File stagingRoot, String archiveEntryName) throws IOException {
        if (stagingRoot == null || archiveEntryName == null || archiveEntryName.isEmpty()) {
            throw new IOException("Archive entry path is empty");
        }
        File relativeEntry = new File(archiveEntryName);
        if (relativeEntry.isAbsolute() || archiveEntryName.startsWith("/") ||
            archiveEntryName.startsWith("\\\\") ||
            archiveEntryName.matches("^[A-Za-z]:.*")) {
            throw new IOException("Absolute archive entry paths are not allowed: " + archiveEntryName);
        }

        File canonicalRoot = stagingRoot.getCanonicalFile();
        File target = new File(canonicalRoot, archiveEntryName).getCanonicalFile();
        String rootPrefix = canonicalRoot.getPath() + File.separator;
        if (!target.getPath().startsWith(rootPrefix)) {
            throw new IOException("Archive entry escapes the staging directory: " + archiveEntryName);
        }
        return target;
    }
}
