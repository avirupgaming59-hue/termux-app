package com.termux.app.security;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class TermuxPathSecurityTest {
    @Test public void acceptsRootAndDescendant() throws IOException {
        File root=Files.createTempDirectory("termux-root-").toFile();
        File child=new File(root,"home/.config");
        assertTrue(child.mkdirs());
        assertEquals(root.getCanonicalFile(),TermuxPathSecurity.resolveWithin(root,root));
        assertEquals(child.getCanonicalFile(),TermuxPathSecurity.resolveWithin(child,root));
        assertTrue(TermuxPathSecurity.isStrictDescendant(child,root));
    }
    @Test public void rejectsSiblingWithSharedStringPrefix() throws IOException {
        File parent=Files.createTempDirectory("termux-prefix-").toFile();
        File root=new File(parent,"files"), sibling=new File(parent,"files-evil");
        assertTrue(root.mkdir()); assertTrue(sibling.mkdir());
        try { TermuxPathSecurity.resolveWithin(sibling,root); fail("sibling path accepted"); }
        catch(IOException expected) { assertFalse(TermuxPathSecurity.isStrictDescendant(sibling,root)); }
    }
    @Test public void rejectsParentTraversal() throws IOException {
        File root=Files.createTempDirectory("termux-traversal-").toFile();
        File escaped=new File(root,"../outside");
        try { TermuxPathSecurity.resolveWithin(escaped,root); fail("traversal accepted"); }
        catch(IOException expected) { assertFalse(TermuxPathSecurity.isStrictDescendant(escaped,root)); }
    }
    @Test public void rejectsSymlinkEscape() throws IOException {
        File parent=Files.createTempDirectory("termux-link-").toFile();
        File root=new File(parent,"home"), outside=new File(parent,"outside");
        assertTrue(root.mkdir()); assertTrue(outside.mkdir());
        File secret=new File(outside,"secret"); assertTrue(secret.createNewFile());
        File link=new File(root,"escape");
        try { Files.createSymbolicLink(link.toPath(),outside.toPath()); }
        catch(UnsupportedOperationException | SecurityException error) { return; }
        try { TermuxPathSecurity.resolveWithin(new File(link,"secret"),root); fail("symlink escape accepted"); }
        catch(IOException expected) { assertFalse(TermuxPathSecurity.isStrictDescendant(new File(link,"secret"),root)); }
    }
}
