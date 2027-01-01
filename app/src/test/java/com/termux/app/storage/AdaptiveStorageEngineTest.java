package com.termux.app.storage;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AdaptiveStorageEngineTest {

    @Test
    public void onlyTheTwoRegenerablePackageCacheRootsAreEligible() {
        assertEquals("Termux-Cache/npm/_cacache",
            AdaptiveStorageEngine.destinationForManagedCache(".npm/_cacache"));
        assertEquals("Termux-Cache/bun/install-cache",
            AdaptiveStorageEngine.destinationForManagedCache(".bun/install/cache"));

        assertEquals(null, AdaptiveStorageEngine.destinationForManagedCache(".cache"));
        assertEquals(null, AdaptiveStorageEngine.destinationForManagedCache(".cache/opencode"));
        assertEquals(null, AdaptiveStorageEngine.destinationForManagedCache(".local/share/opencode"));
        assertEquals(null, AdaptiveStorageEngine.destinationForManagedCache(".config"));
        assertEquals(null, AdaptiveStorageEngine.destinationForManagedCache("projects"));
        assertEquals(null, AdaptiveStorageEngine.destinationForManagedCache("bin"));
    }

    @Test
    public void bothAccessAndModificationTimesMustBeOlderThanTheCutoff() {
        long cutoff = 1_800_000_000L;
        assertTrue(AdaptiveStorageEngine.isOldEnoughForOffload(cutoff - 1, cutoff - 2, cutoff));
        assertFalse(AdaptiveStorageEngine.isOldEnoughForOffload(cutoff, cutoff - 2, cutoff));
        assertFalse(AdaptiveStorageEngine.isOldEnoughForOffload(cutoff - 2, cutoff, cutoff));
        assertFalse(AdaptiveStorageEngine.isOldEnoughForOffload(0, cutoff - 2, cutoff));
        assertFalse(AdaptiveStorageEngine.isOldEnoughForOffload(cutoff - 2, 0, cutoff));
        assertFalse(AdaptiveStorageEngine.isOldEnoughForOffload(cutoff + 1, cutoff + 1, cutoff));
    }
}
