package com.termux.app.storage;

import org.junit.Assert;
import org.junit.Test;

public class DriveWorkspaceManagerTest {
    @Test
    public void identicalSha256ValuesDoNotNeedAnotherBackup() {
        Assert.assertFalse(DriveWorkspaceManager.hasMismatch(
            "0123456789abcdef", "0123456789ABCDEF"));
    }

    @Test
    public void modifiedDriveContentIsMarkedForBackup() {
        Assert.assertTrue(DriveWorkspaceManager.hasMismatch(
            "local-content-sha256", "older-drive-content-sha256"));
    }

    @Test
    public void missingDriveFileIsMarkedForBackup() {
        Assert.assertTrue(DriveWorkspaceManager.hasMismatch("local-content-sha256", null));
    }

    @Test
    public void missingLocalHashIsNeverTreatedAsVerified() {
        Assert.assertTrue(DriveWorkspaceManager.hasMismatch(null, "drive-content-sha256"));
    }
}
