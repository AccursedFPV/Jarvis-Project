package com.jarvisproject.app

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class LayoutTest {
    private fun dump(view: View, depth: Int = 0, out: StringBuilder) {
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val label = (view as? TextView)?.text?.toString()?.take(30) ?: ""
        out.append("  ".repeat(depth))
            .append("${view.javaClass.simpleName} x=${loc[0]} y=${loc[1]} w=${view.width} h=${view.height} vis=${view.visibility} '$label'\n")
        if (view is ViewGroup) for (i in 0 until view.childCount) dump(view.getChildAt(i), depth + 1, out)
    }

    @Test
    fun screenLaysOut() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val activity = controller.get()
        activity.getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://100.1.2.3:8787").putString("token", "t").apply()
        controller.setup()
        val root = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 2400)
        val out = StringBuilder()
        dump(activity.findViewById(android.R.id.content), 0, out)
        println(out)

        // Everything the user needs must be on screen and a sensible size.
        fun box(v: View): IntArray { val l = IntArray(2); v.getLocationInWindow(l); return intArrayOf(l[0], l[1], v.width, v.height) }
        fun onScreen(v: View, what: String) {
            val (x, y, w, h) = box(v).toList()
            assert(w > 0 && h > 0 && x >= 0 && y >= 0 && x + w <= 1080 && y + h <= 2400) { "$what is off screen or empty: x=$x y=$y w=$w h=$h" }
        }
        val all = mutableListOf<View>()
        fun walk(v: View) { all.add(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(activity.findViewById(android.R.id.content))
        fun byText(t: String) = all.first { (it as? TextView)?.text?.toString() == t }
        for (label in listOf("J A R V I S", "New", "Settings", "+", "Send", "Tap to talk")) onScreen(byText(label), label)
        onScreen(all.first { it is android.widget.EditText }, "text box")
        val scroll = all.first { it is android.widget.ScrollView }
        assert(scroll.height > 1200) { "conversation area too small: ${scroll.height}" }
    }
}
