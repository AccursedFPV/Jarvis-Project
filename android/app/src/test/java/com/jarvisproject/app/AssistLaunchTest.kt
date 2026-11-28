package com.jarvisproject.app

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistLaunchTest {
    private fun texts(v: View, out: MutableList<String>) {
        (v as? TextView)?.let { out.add(it.text.toString()) }
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
    }

    private fun launch(listen: Boolean): List<String> {
        val intent = Intent().putExtra(MainActivity.EXTRA_LISTEN, listen)
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent)
        controller.get().getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://100.1.2.3:8787").putString("token", "t").apply()
        // Grant the microphone so the launch goes as far as the recognizer.
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        controller.setup()
        val out = mutableListOf<String>()
        texts(controller.get().findViewById(android.R.id.content), out)
        return out
    }

    @Test
    fun powerButtonLaunchStartsListening() {
        val shown = launch(listen = true)
        assertTrue(shown.toString(), shown.any { it.startsWith("Listening") })
    }

    @Test
    fun normalLaunchDoesNotListen() {
        val shown = launch(listen = false)
        assertTrue(shown.toString(), shown.none { it.startsWith("Listening") })
        assertTrue(shown.toString(), shown.contains("Tap to talk"))
    }
}
