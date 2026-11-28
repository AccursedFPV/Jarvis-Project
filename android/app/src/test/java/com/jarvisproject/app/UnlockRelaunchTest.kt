package com.jarvisproject.app

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnlockRelaunchTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun clear() {
        UnlockWatch.disarm()
        shadowOf(app).clearNextStartedActivities()
    }

    private fun unlock() {
        val receiver = UnlockRelauncher(app)
        receiver.register()
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        receiver.unregister()
    }

    @Test
    fun unlockAfterPowerButtonOpensJarvis() {
        UnlockWatch.arm()
        unlock()
        val started = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
    }

    @Test
    fun ordinaryUnlockDoesNothing() {
        unlock()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun onlyTheFirstUnlockCounts() {
        UnlockWatch.arm()
        unlock()
        shadowOf(app).nextStartedActivity
        unlock()
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
