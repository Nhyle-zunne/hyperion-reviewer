package com.nhyle.hyperionmaritime.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LearningProgressUpgradePauseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("learning-progress-upgrade-pause-test", Context.MODE_PRIVATE)
    private val lastSuccess = 1_800_000_000_000L

    @Test
    fun sameBuildPausesAcrossInstancesButUpgradeRetriesWithoutAcknowledgingPendingProgress() {
        prefs.edit().putLong("last_successful_sync_at", lastSuccess).putString(
            "last_verified_local_storage_hash", "previously-acknowledged"
        ).commit()
        assertTrue(LearningProgressUpgradePause(prefs, 80).recordRejection(426))

        val sameBuild = LearningProgressUpgradePause(prefs, 80)
        assertTrue(sameBuild.isActive())
        val upgraded = LearningProgressUpgradePause(prefs, 81)
        assertFalse(upgraded.isActive())
        assertTrue(upgraded.isRetryPending())
        assertEquals(lastSuccess, prefs.getLong("last_successful_sync_at", 0))
        assertEquals("previously-acknowledged", prefs.getString("last_verified_local_storage_hash", null))

        prefs.edit().also(upgraded::clearOnSuccess).commit()
        assertFalse(sameBuild.isActive())
        assertFalse(upgraded.isRetryPending())
    }

    @Test
    fun onlyUpgradeRequiredPausesThisBuild() {
        val pause = LearningProgressUpgradePause(prefs, 80)
        assertFalse(pause.isRetryPending())
        for (status in listOf(401, 403, 409, 410, 429, 500)) {
            assertFalse(pause.recordRejection(status))
        }
        assertFalse(pause.isRetryPending())

        assertTrue(pause.recordRejection(426))
        assertTrue(pause.isActive())
        assertFalse(pause.recordRejection(403))
        assertTrue(pause.isActive())
        assertTrue(pause.isRetryPending())
    }
}
