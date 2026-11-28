package com.jarvisproject.app

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTest {
    private fun all(v: View): List<View> {
        val out = mutableListOf(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) out.addAll(all(v.getChildAt(i)))
        return out
    }

    @Test
    fun settingsOffersAVoicePicker() {
        RuntimeEnvironment.getApplication().getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://100.1.2.3:8787").putString("token", "t").apply()
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        all(screen.findViewById(android.R.id.content))
            .first { (it as? Button)?.text == "Settings" }.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        val labels = all(dialog.window!!.decorView).mapNotNull { (it as? TextView)?.text?.toString() }
        assertTrue(labels.toString(), labels.any { it.startsWith("Voice:") })
    }
}
