package com.termux.app.storage;

import org.junit.Assert;
import org.junit.Test;

import java.util.concurrent.TimeUnit;

public class WeeklyDriveBackupSchedulerTest {
    @Test
    public void weeklyBackupPeriodIsExactlySevenDays() {
        Assert.assertEquals(TimeUnit.DAYS.toMillis(7),
            WeeklyDriveBackupScheduler.PERIOD_MILLIS);
    }

    @Test
    public void weeklyBackupJobDoesNotReuseLegacyDailyJobIds() {
        Assert.assertNotEquals(WeeklyDriveBackupScheduler.LEGACY_DAILY_JOB_ID,
            WeeklyDriveBackupScheduler.WEEKLY_JOB_ID);
        Assert.assertNotEquals(WeeklyDriveBackupScheduler.LEGACY_INITIAL_JOB_ID,
            WeeklyDriveBackupScheduler.WEEKLY_JOB_ID);
    }
}
