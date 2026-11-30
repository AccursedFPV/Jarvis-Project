package com.jarvisproject.app

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTest {
    private lateinit var http: MockWebServer
    private val paths = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun start() {
        http = MockWebServer()
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
                paths.add(path)
                val body = when {
                    path.startsWith("/history") && url.queryParameter("before") == null -> """
                        {"more":true,"cursor":"c2:0","total":4,"messages":[
                         {"role":"user","text":"what is my dog's name","files":[],"at":1764500000,"chat":"c2","chat_started":1764500000,"first_in_chat":true},
                         {"role":"assistant","text":"Your dog is **Rex**.","files":[],"at":1764500010,"chat":"c2","chat_started":1764500000,"first_in_chat":false}]}"""
                    path.startsWith("/history") -> """
                        {"more":false,"cursor":"c1:0","total":4,"messages":[
                         {"role":"user","text":"remember my editor is vim","files":["note.txt"],"at":1764400000,"chat":"c1","chat_started":1764400000,"first_in_chat":true},
                         {"role":"assistant","text":"Noted.","files":[],"at":1764400010,"chat":"c1","chat_started":1764400000,"first_in_chat":false}]}"""
                    path == "/chats" -> """{"id":"c3","title":"New chat"}"""
                    else -> "{}"
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body.trimIndent())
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
            if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what; paths=$paths")
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun historyLoadsPagesBackAndSurvivesNew() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val root = screen.findViewById<View>(android.R.id.content)
        waitFor("history") { texts(root).contains("what is my dog's name") }
        assertTrue(texts(root).toString(), texts(root).contains("Your dog is Rex."))   // Markdown drawn
        assertTrue(texts(root).any { it.contains("·") })                               // a date divider
        assertTrue(texts(root).none { it == "Ask me anything." })

        all(root).first { (it as? Button)?.text == "Load earlier messages" }.performClick()
        waitFor("earlier page") { texts(root).contains("Noted.") }
        assertTrue(paths.toString(), paths.any { it.contains("before=c2%3A0") || it.contains("before=c2:0") })
        val order = texts(root)
        assertTrue("older messages go above newer ones", order.indexOf("Noted.") < order.indexOf("what is my dog's name"))
        assertTrue(order.contains("remember my editor is vim\n[file] note.txt"))
        assertTrue("no more pages", all(root).none { (it as? Button)?.text == "Load earlier messages" })

        all(root).first { (it as? Button)?.text == "New" }.performClick()
        waitFor("new conversation divider") { texts(root).any { it.startsWith("New conversation") } }
        assertTrue("New keeps the history on screen", texts(root).contains("what is my dog's name"))
        assertEquals("c3", RuntimeEnvironment.getApplication().getSharedPreferences("jarvis", 0).getString("chat", ""))
    }
}
