package com.jarvisproject.app

import android.app.KeyguardManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LockScreenTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val keyguard get() = shadowOf(app.getSystemService(KeyguardManager::class.java))

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        app.getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://100.1.2.3:8787").putString("token", "t").apply()
    }

    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> {
        out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out)
        return out
    }

    private fun cover(c: ActivityController<MainActivity>): View =
        all(c.get().findViewById(android.R.id.content)).first { (it as? TextView)?.text == "Unlock to use Jarvis" }

    private fun listening(c: ActivityController<MainActivity>): Boolean =
        all(c.get().findViewById(android.R.id.content)).any { (it as? TextView)?.text?.startsWith("Listening") == true }

    private fun powerButton(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(MainActivity.EXTRA_LISTEN, true)).setup()

    @Test
    fun lockedPhoneIsCoveredUntilUnlocked() {
        keyguard.setKeyguardLocked(true)
        val c = powerButton()
        assertEquals(View.VISIBLE, cover(c).visibility)
        assertFalse("must not listen while locked", listening(c))

        keyguard.setKeyguardLocked(false)   // the user unlocks: callback succeeds
        assertEquals(View.GONE, cover(c).visibility)
        assertTrue("listens after unlock", listening(c))
    }

    @Test
    fun cancelledUnlockClosesJarvis() {
        keyguard.setKeyguardLocked(true)
        val c = powerButton()
        keyguard.setKeyguardLocked(true)    // still locked: callback is cancelled
        assertTrue(c.get().isFinishing)
    }

    @Test
    fun unlockedPhoneNeedsNoCover() {
        keyguard.setKeyguardLocked(false)
        val c = powerButton()
        assertEquals(View.GONE, cover(c).visibility)
        assertTrue(listening(c))
    }
}
