package com.termux.app.activities;

import org.junit.Assert;
import org.junit.Test;

public class RepositoryInstallerActivityTest {

    @Test
    public void previewServersBindOnlyToLoopback() {
        String script = RepositoryInstallerActivity.installerScript();
        Assert.assertTrue(script.contains("--host 127.0.0.1"));
        Assert.assertTrue(script.contains("php -S 127.0.0.1:$PORT"));
        Assert.assertTrue(script.contains("--bind 127.0.0.1"));
        Assert.assertFalse(script.contains("0.0.0.0"));
    }
}