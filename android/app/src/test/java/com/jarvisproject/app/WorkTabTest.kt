package com.jarvisproject.app

import android.app.AlertDialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkTabTest {
    private lateinit var http: MockWebServer
    private val requests = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    private fun week(start: String, title: String) = """
        {"week_start":"$start","title":"$title","today":"2026-11-30",
         "week_total":"40h","period":"Nov 23 to Dec 4","period_total":"40h","notes":["Mon Nov 23 is 1m over 8 hours"],
         "days":[
          {"date":"2026-11-30","label":"Mon Nov 30","today":true,"holiday":false,"empty":false,
           "clock_in":"8:50 AM","lunch_out":null,"lunch_in":null,"clock_out":null,
           "worked":"","done":false,"suggested_out":"5:20 PM","next":"lunch_out"},
          {"date":"2026-11-26","label":"Thu Nov 26","today":false,"holiday":true,"empty":false,
           "clock_in":null,"lunch_out":null,"lunch_in":null,"clock_out":null,
           "worked":"8h","done":true,"suggested_out":null,"next":null},
          {"date":"2026-11-24","label":"Tue Nov 24","today":false,"holiday":false,"empty":false,
           "clock_in":"8:45 AM","lunch_out":"1:00 PM","lunch_in":"1:30 PM","clock_out":"5:15 PM",
           "worked":"8h","done":true,"suggested_out":null,"next":null}]}
    """.trimIndent()

    @Before
    fun start() {
        http = MockWebServer()
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath + (request.requestUrl!!.encodedQuery?.let { "?$it" } ?: "")
                requests.add(request.method!! + " " + path to request.body.readUtf8())
                val body = when {
                    path.startsWith("/timelog?week=2026-11-23") -> week("2026-11-23", "Week of Nov 23 to Nov 27")
                    path.startsWith("/timelog") -> week("2026-11-30", "Week of Nov 30 to Dec 4")
                    path == "/health" -> """{"ok":true}"""
                    else -> "{}"
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
            }
        }
        http.start()
        RuntimeEnvironment.getApplication().getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://127.0.0.1:${http.port}").putString("token", "t").apply()
    }

    @After
    fun stop() = http.shutdown()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(v: View) = all(v).mapNotNull { (it as? TextView)?.text?.toString() }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what; requests=$requests")
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun button(root: View, label: String) = all(root).first { (it as? Button)?.text?.toString() == label } as Button

    @Test
    fun workTabShowsTheWeekPunchesAndEdits() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val root = screen.findViewById<View>(android.R.id.content)
        button(root, "Work").performClick()
        waitFor("the week") { texts(root).any { it == "Week of Nov 30 to Dec 4" } }

        val shown = texts(root)
        assertTrue(shown.toString(), shown.any { it.startsWith("MON NOV 30") && it.contains("TODAY") })
        assertTrue(shown.toString(), shown.contains("Clock out at 5:20 PM"))
        assertTrue(shown.toString(), shown.contains("In 8:45 AM    Lunch 1:00 PM - 1:30 PM"))
        assertTrue(shown.toString(), shown.contains("Paid holiday 8h"))
        assertTrue(shown.toString(), shown.any { it.contains("Pay period Nov 23 to Dec 4: 40h") })
        assertTrue(shown.toString(), shown.any { it.startsWith("Note: ") })
        // The chat is hidden while Work is shown.
        assertEquals(View.GONE, all(root).first { (it as? Button)?.text == "Tap to talk" }.let { v ->
            var p = v.parent as View; while (p.parent is View && (p.parent as View).id != android.R.id.content && p.visibility == View.VISIBLE) p = p.parent as View; p.visibility })

        // Punch: lunch out is next; it stamps the phone's time on today.
        button(root, "Lunch out").performClick()
        waitFor("the punch") { requests.any { it.first == "POST /timelog" } }
        val punch = JSONObject(requests.last { it.first == "POST /timelog" }.second)
        assertEquals(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()), punch.getString("date"))
        assertTrue(punch.toString(), punch.getString("lunch_out").matches(Regex("\\d{1,2}:\\d{2} (AM|PM)")))

        // Tap a day: the editor opens with its times; Save sends them.
        all(root).first { (it as? TextView)?.text?.toString()?.startsWith("TUE NOV 24") == true }.let { (it.parent.parent as View).performClick() }
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val boxes = all(dialog.window!!.decorView).filterIsInstance<EditText>()
        assertEquals(listOf("8:45 AM", "1:00 PM", "1:30 PM", "5:15 PM"), boxes.map { it.text.toString() })
        boxes[3].setText("5:18 PM")
        requests.clear()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("the edit") { requests.any { it.first == "POST /timelog" } }
        val edit = JSONObject(requests.last { it.first == "POST /timelog" }.second)
        assertEquals("2026-11-24", edit.getString("date"))
        assertEquals("5:18 PM", edit.getString("clock_out"))
        assertEquals(false, edit.getBoolean("holiday"))

        // The arrow goes to the previous week.
        button(root, "<").performClick()
        waitFor("last week") { requests.any { it.first.startsWith("GET /timelog?week=2026-11-23") } }
    }

    @Test
    fun quickArrowTapsAddUpInsteadOfBeingDropped() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val root = screen.findViewById<View>(android.R.id.content)
        button(root, "Work").performClick()
        waitFor("the week") { texts(root).any { it == "Week of Nov 30 to Dec 4" } }
        requests.clear()
        repeat(3) { button(root, "<").performClick() }   // faster than the server answers
        waitFor("three weeks back") { requests.any { it.first.startsWith("GET /timelog?week=2026-11-09") } }
    }

    @Test
    fun deletingADayAsksFirst() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val root = screen.findViewById<View>(android.R.id.content)
        button(root, "Work").performClick()
        waitFor("the week") { texts(root).any { it == "Week of Nov 30 to Dec 4" } }
        all(root).first { (it as? TextView)?.text?.toString()?.startsWith("TUE NOV 24") == true }.let { (it.parent.parent as View).performClick() }
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val confirm = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(requests.none { it.first.startsWith("DELETE") })
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("the delete") { requests.any { it.first == "DELETE /timelog/2026-11-24" } }
    }
}
