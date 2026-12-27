package com.termux.app.security;

import java.io.File;
import java.io.IOException;

/** Canonical path-boundary checks for exported Termux file providers. */
public final class TermuxPathSecurity {
    private TermuxPathSecurity() { }

    /** Resolve a path and require it to be the root or a descendant of that root. */
    public static File resolveWithin(File candidate, File root) throws IOException {
        if (candidate == null || root == null) throw new IOException("Missing path");
        File canonicalRoot = root.getCanonicalFile();
        File canonicalCandidate = candidate.getCanonicalFile();
        String rootPath = canonicalRoot.getPath();
        String candidatePath = canonicalCandidate.getPath();
        String boundary = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        if (!candidatePath.equals(rootPath) && !candidatePath.startsWith(boundary)) {
            throw new IOException("Path escapes permitted directory");
        }
        return canonicalCandidate;
    }

    /** True only for a strict descendant; false for invalid or out-of-root paths. */
    public static boolean isStrictDescendant(File candidate, File root) {
        try {
            File resolved = resolveWithin(candidate, root);
            String rootPath = root.getCanonicalPath();
            String boundary = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
            return resolved.getPath().startsWith(boundary);
        } catch (IOException error) {
            return false;
        }
    }
}
