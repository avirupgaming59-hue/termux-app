package com.termux.app.storage;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * File operations restricted to one explicitly supplied root directory.
 * Symbolic links are rejected so the manager cannot escape its selected root.
 */
public final class TermuxFileManagerStorage {
    public static final int MAX_EDIT_BYTES = 1024 * 1024;
    private static final int COPY_BUFFER_BYTES = 64 * 1024;

    private TermuxFileManagerStorage() {}

    public static File requireSafe(File root, File candidate) throws IOException {
        if (root == null || candidate == null) throw new IOException("A file path is missing.");
        File canonicalRoot = root.getCanonicalFile();
        File absoluteCandidate = candidate.getAbsoluteFile();
        String absolutePath = absoluteCandidate.getPath();
        String canonicalPath = absoluteCandidate.getCanonicalPath();

        // Reject symbolic links and non-normalized paths. All paths built by the UI
        // are rooted in canonical directories, so a mismatch indicates a link/traversal.
        if (!canonicalPath.equals(absolutePath)) {
            throw new IOException("Symbolic links or path traversal are not allowed.");
        }

        String rootPath = canonicalRoot.getPath();
        if (!canonicalPath.equals(rootPath) &&
            !canonicalPath.startsWith(rootPath + File.separator)) {
            throw new IOException("Access outside the selected storage root is blocked.");
        }
        return absoluteCandidate;
    }

    public static List<File> listChildren(File root, File directory) throws IOException {
        File safeDirectory = requireSafe(root, directory);
        if (!safeDirectory.isDirectory()) throw new IOException("This item is not a directory.");
        File[] children = safeDirectory.listFiles();
        if (children == null) throw new IOException("The directory cannot be read.");

        List<File> result = new ArrayList<>();
        for (File child : children) {
            try {
                result.add(requireSafe(root, child));
            } catch (IOException ignored) {
                // Do not expose symbolic links or entries resolving outside this root.
            }
        }
        result.sort(Comparator
            .comparing((File f) -> !f.isDirectory())
            .thenComparing(f -> f.getName().toLowerCase()));
        return result;
    }

    public static String readUtf8Text(File root, File file) throws IOException {
        File safeFile = requireSafe(root, file);
        if (!safeFile.isFile()) throw new IOException("Only regular files can be edited.");
        long length = safeFile.length();
        if (length > MAX_EDIT_BYTES) {
            throw new IOException("This file is larger than the 1 MiB text-editor limit.");
        }
        byte[] bytes = new byte[(int) length];
        try (FileInputStream input = new FileInputStream(safeFile)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new IOException("The file changed while it was being read.");
                offset += count;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("This file is not valid UTF-8 text and cannot be edited here.", e);
        }
    }

    public static void writeUtf8TextAtomically(File root, File file, String text) throws IOException {
        File safeFile = requireSafe(root, file);
        File parent = safeFile.getParentFile();
        if (parent == null || !parent.isDirectory()) throw new IOException("The parent directory is unavailable.");
        if (safeFile.exists() && !safeFile.isFile()) throw new IOException("The selected item is not a regular file.");

        File temporary = new File(parent, "." + safeFile.getName() + ".termux-edit.tmp");
        File backup = new File(parent, "." + safeFile.getName() + ".termux-edit.bak");
        requireSafe(root, temporary);
        requireSafe(root, backup);
        if (temporary.exists() || backup.exists()) {
            throw new IOException("A temporary editor file already exists. Rename or remove it first.");
        }

        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream output = new FileOutputStream(temporary, false)) {
            output.write(content);
            output.getFD().sync();
        }

        boolean hadOriginal = safeFile.exists();
        if (hadOriginal && !safeFile.renameTo(backup)) {
            temporary.delete();
            throw new IOException("Could not safely preserve the original file before saving.");
        }
        if (!temporary.renameTo(safeFile)) {
            if (hadOriginal) backup.renameTo(safeFile);
            temporary.delete();
            throw new IOException("Could not replace the original file. The previous content was preserved where possible.");
        }
        if (hadOriginal && backup.exists() && !backup.delete()) {
            // The replacement succeeded; leave the backup rather than risk data loss.
        }
    }

    public static File uniqueChild(File root, File directory, String requestedName) throws IOException {
        validateName(requestedName);
        File safeDirectory = requireSafe(root, directory);
        if (!safeDirectory.isDirectory()) throw new IOException("Destination is not a directory.");
        File candidate = requireSafe(root, new File(safeDirectory, requestedName));
        if (!candidate.exists()) return candidate;

        String name = requestedName;
        String extension = "";
        int dot = requestedName.lastIndexOf('.');
        if (dot > 0 && dot < requestedName.length() - 1) {
            name = requestedName.substring(0, dot);
            extension = requestedName.substring(dot);
        }
        for (int i = 1; i < 10000; i++) {
            candidate = requireSafe(root, new File(safeDirectory, name + " (" + i + ")" + extension));
            if (!candidate.exists()) return candidate;
        }
        throw new IOException("Could not find an unused destination name.");
    }

    public static void validateName(String name) throws IOException {
        if (name == null || name.trim().isEmpty() || ".".equals(name) || "..".equals(name)) {
            throw new IOException("Enter a valid file or folder name.");
        }
        if (name.length() > 240 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 ||
            name.indexOf('\0') >= 0) {
            throw new IOException("The name contains an unsupported character or is too long.");
        }
    }

    public static void createFile(File root, File directory, String name) throws IOException {
        File file = uniqueChild(root, directory, name);
        if (!file.createNewFile()) throw new IOException("The new file could not be created.");
    }

    public static void createDirectory(File root, File directory, String name) throws IOException {
        File child = uniqueChild(root, directory, name);
        if (!child.mkdir()) throw new IOException("The new folder could not be created.");
    }

    public static void rename(File root, File source, String newName) throws IOException {
        File safeSource = requireSafe(root, source);
        if (safeSource.equals(root.getCanonicalFile())) throw new IOException("The storage root cannot be renamed.");
        validateName(newName);
        File destination = requireSafe(root, new File(safeSource.getParentFile(), newName));
        if (destination.exists()) throw new IOException("An item with that name already exists.");
        if (!safeSource.renameTo(destination)) throw new IOException("The item could not be renamed.");
    }

    public static void copy(File sourceRoot, File source, File destinationRoot,
                            File destinationDirectory, boolean move) throws IOException {
        File safeSource = requireSafe(sourceRoot, source);
        File safeDestinationDirectory = requireSafe(destinationRoot, destinationDirectory);
        if (!safeDestinationDirectory.isDirectory()) throw new IOException("Destination is not a directory.");

        String sourcePath = safeSource.getCanonicalPath();
        String destinationPath = safeDestinationDirectory.getCanonicalPath();
        if (safeSource.isDirectory() &&
            (destinationPath.equals(sourcePath) ||
                destinationPath.startsWith(sourcePath + File.separator))) {
            throw new IOException("A folder cannot be copied into itself or one of its descendants.");
        }

        File destination = uniqueChild(destinationRoot, safeDestinationDirectory, safeSource.getName());
        try {
            copyTree(sourceRoot, safeSource, destinationRoot, destination);
        } catch (IOException | RuntimeException error) {
            // Remove an incomplete destination so failed copies never leave a misleading
            // half-project behind. The source is not touched until a full copy has succeeded.
            if (destination.exists()) {
                try {
                    deleteTree(destinationRoot, destination);
                } catch (IOException cleanupError) {
                    error.addSuppressed(cleanupError);
                }
            }
            throw error;
        }
        if (move) deleteTree(sourceRoot, safeSource);
    }

    private static void copyTree(File sourceRoot, File source, File destinationRoot,
                                 File destination) throws IOException {
        File safeSource = requireSafe(sourceRoot, source);
        File safeDestination = requireSafe(destinationRoot, destination);
        if (safeSource.isDirectory()) {
            if (!safeDestination.mkdir()) throw new IOException("Could not create destination folder: " + safeDestination.getName());
            File[] children = safeSource.listFiles();
            if (children == null) throw new IOException("Could not list source folder: " + safeSource.getName());
            for (File child : children) {
                File safeChild = requireSafe(sourceRoot, child);
                copyTree(sourceRoot, safeChild, destinationRoot,
                    new File(safeDestination, safeChild.getName()));
            }
        } else if (safeSource.isFile()) {
            try (FileInputStream input = new FileInputStream(safeSource);
                 FileOutputStream output = new FileOutputStream(safeDestination, false)) {
                byte[] buffer = new byte[COPY_BUFFER_BYTES];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            } catch (IOException e) {
                safeDestination.delete();
                throw e;
            }
        } else {
            throw new IOException("Only regular files and folders can be copied.");
        }
    }

    /**
     * Write a directory tree as a ZIP archive without closing the caller-owned output stream.
     * Every path is validated against the selected root before being read.
     */
    public static void writeDirectoryZip(File root, File directory, OutputStream destination)
        throws IOException {
        File safeDirectory = requireSafe(root, directory);
        if (!safeDirectory.isDirectory()) throw new IOException("The selected item is not a folder.");
        if (destination == null) throw new IOException("The export destination is unavailable.");

        ZipOutputStream zip = new ZipOutputStream(destination);
        File[] children = safeDirectory.listFiles();
        if (children == null) throw new IOException("Could not list the folder to archive.");
        for (File child : children) {
            File safeChild = requireSafe(root, child);
            appendZipEntry(root, safeChild, safeChild.getName(), zip);
        }
        zip.finish();
        zip.flush();
    }

    private static void appendZipEntry(File root, File source, String archivePath,
                                       ZipOutputStream zip) throws IOException {
        File safeSource = requireSafe(root, source);
        if (safeSource.isDirectory()) {
            String directoryName = archivePath.endsWith("/") ? archivePath : archivePath + "/";
            zip.putNextEntry(new ZipEntry(directoryName));
            zip.closeEntry();
            File[] children = safeSource.listFiles();
            if (children == null) throw new IOException("Could not read folder: " + safeSource.getName());
            for (File child : children) {
                File safeChild = requireSafe(root, child);
                appendZipEntry(root, safeChild, directoryName + safeChild.getName(), zip);
            }
        } else if (safeSource.isFile()) {
            zip.putNextEntry(new ZipEntry(archivePath));
            try (FileInputStream input = new FileInputStream(safeSource)) {
                byte[] buffer = new byte[COPY_BUFFER_BYTES];
                int count;
                while ((count = input.read(buffer)) != -1) zip.write(buffer, 0, count);
            }
            zip.closeEntry();
        } else {
            throw new IOException("Only regular files and folders can be archived.");
        }
    }

    public static void delete(File root, File target) throws IOException {
        File safeTarget = requireSafe(root, target);
        if (safeTarget.equals(root.getCanonicalFile())) throw new IOException("The storage root cannot be deleted.");
        deleteTree(root, safeTarget);
    }

    private static void deleteTree(File root, File target) throws IOException {
        File safeTarget = requireSafe(root, target);
        if (safeTarget.isDirectory()) {
            File[] children = safeTarget.listFiles();
            if (children == null) throw new IOException("Could not list folder before deleting it.");
            for (File child : children) deleteTree(root, child);
        }
        if (!safeTarget.delete()) throw new IOException("Could not delete: " + safeTarget.getName());
    }
}
