package com.jarvisproject.app

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashReportTest {
    private fun texts(v: View): List<String> {
        val out = mutableListOf<String>()
        (v as? TextView)?.let { out.add(it.text.toString()) }
        if (v is ViewGroup) for (i in 0 until v.childCount) out.addAll(texts(v.getChildAt(i)))
        return out
    }

    @Test
    fun lastCrashIsShownOnceThenTheAppCarriesOn() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://100.1.2.3:8787").putString("token", "t").apply()
        File(app.filesDir, JarvisApp.CRASH_FILE).writeText("java.lang.IllegalStateException: boom")

        val first = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val shown = texts(first.findViewById(android.R.id.content))
        assertTrue(shown.toString(), shown.any { it.contains("boom") })
        assertFalse(File(app.filesDir, JarvisApp.CRASH_FILE).exists())

        val second = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val normal = texts(second.findViewById(android.R.id.content))
        assertTrue(normal.toString(), normal.contains("Tap to talk"))
    }
}
