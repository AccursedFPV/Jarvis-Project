package com.jarvisproject.app

import android.app.KeyguardManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowVoiceInteractionSession

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PowerButtonTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val keyguard get() = shadowOf(app.getSystemService(KeyguardManager::class.java))

    @Before
    fun setUp() {
        UnlockWatch.disarm()
        shadowOf(app).clearNextStartedActivities()
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        app.getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://100.1.2.3:8787").putString("token", "t").apply()
    }

    private fun texts(v: View): List<View> {
        val out = mutableListOf(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) out.addAll(texts(v.getChildAt(i)))
        return out
    }

    /** What Android does on a long press: create the session, then show it. Returns what it opened. */
    private fun pressPower(): Intent? {
        val session = AssistSession(app)
        val fake = Shadow.extract<ShadowVoiceInteractionSession>(session)
        fake.create()
        session.onShow(null, 0)
        return fake.lastAssistantActivityIntent ?: shadowOf(app).nextStartedActivity
    }

    @Test
    fun unlockedPhoneOpensJarvisWithoutListening() {
        keyguard.setKeyguardLocked(false)
        val started = pressPower()!!
        assertEquals(MainActivity::class.java.name, started.component?.className)

        val screen = Robolectric.buildActivity(MainActivity::class.java, started).setup().get()
        val views = texts(screen.findViewById(android.R.id.content))
        assertFalse("must not start listening by itself",
            views.any { (it as? TextView)?.text?.startsWith("Listening") == true })
        assertTrue(views.any { (it as? TextView)?.text == "Tap to talk" })
    }

    @Test
    fun lockedPhoneShowsNothingThenOpensAfterUnlock() {
        keyguard.setKeyguardLocked(true)
        assertNull("nothing may open on the lock screen", pressPower())

        val receiver = UnlockRelauncher(app)
        receiver.register()
        keyguard.setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        receiver.unregister()
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
    }

    @Test
    fun screenShownWhileLockedIsCovered() {
        keyguard.setKeyguardLocked(true)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val cover = texts(screen.findViewById(android.R.id.content))
            .first { (it as? TextView)?.text == "Unlock to use Jarvis" }
        assertEquals(View.VISIBLE, cover.visibility)
    }
}
