package com.jarvisproject.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
import java.io.File
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AttachAndVoiceTest {
    private lateinit var http: MockWebServer
    private val hits = Collections.synchronizedList(mutableListOf<String>())
    private val bodies = Collections.synchronizedMap(mutableMapOf<String, ByteArray>())
    private val speakFormats = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun start() {
        http = MockWebServer()
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath
                hits.add(path + (url.encodedQuery?.let { "?$it" } ?: ""))
                bodies[path] = request.body.readByteArray()
                if (path == "/speak") speakFormats.add(org.json.JSONObject(String(bodies[path]!!)).optString("format"))
                return when (path) {
                    "/health" -> json("""{"ok":true,"version":"t","voices":["bm_george","bm_fable"]}""")
                    "/upload" -> json("""{"name":"20261128-notes.txt","kind":"file","bytes":5}""")
                    "/chat" -> json("""{"reply":"Read it. All good.","chat":"c1"}""")
                    // Opus the test JVM cannot decode, so the app must fall back to WAV.
                    "/speak" -> if (speakFormats.last() == "opus")
                        MockResponse().setHeader("Content-Type", "audio/ogg").setBody(Buffer().write("OggS".toByteArray() + ByteArray(60)))
                    else
                        MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(
                            javaClass.classLoader!!.getResourceAsStream("george.wav")!!.readBytes()))
                    else -> json("{}")
                }
            }
        }
        http.start()
        RuntimeEnvironment.getApplication().getSharedPreferences("jarvis", 0).edit()
            .putString("server", "http://127.0.0.1:${http.port}").putString("token", "t").apply()
    }

    private fun json(text: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(text)

    @After
    fun stop() = http.shutdown()

    private fun views(v: View): List<View> {
        val out = mutableListOf(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) out.addAll(views(v.getChildAt(i)))
        return out
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what; hits=$hits")
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun pickedFileIsUploadedAndSentWithTheMessage() {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "notes.txt").apply { writeText("hello") }
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        // The file picker hands back one document.
        val result = Intent().setData(Uri.fromFile(file))
        // Deliver the picker's answer the way Android does (request code 13 = files).
        @Suppress("DEPRECATION")
        screen.javaClass.getDeclaredMethod("onActivityResult", Int::class.java, Int::class.java, Intent::class.java)
            .apply { isAccessible = true }.invoke(screen, 13, Activity.RESULT_OK, result)
        val chip = views(screen.findViewById(android.R.id.content)).firstOrNull { (it as? TextView)?.text?.startsWith("File: notes.txt") == true }
        assertTrue("attachment chip shown", chip != null)

        // Send with no text: the attachment alone is enough.
        views(screen.findViewById(android.R.id.content)).first { (it as? Button)?.text == "Send" }.performClick()
        waitFor("the chat request") { hits.any { it.startsWith("/chat") } }

        assertTrue(hits.toString(), hits.any { it == "/upload?name=notes.txt" })
        assertEquals("hello", String(bodies["/upload"]!!))
        val chat = JSONObject(String(bodies["/chat"]!!))
        assertEquals("Take a look at this.", chat.getString("message"))
        assertEquals("20261128-notes.txt", chat.getJSONArray("files").getJSONObject(0).getString("name"))
        assertEquals("file", chat.getJSONArray("files").getJSONObject(0).getString("kind"))
        waitFor("the reply on screen") {
            views(screen.findViewById(android.R.id.content)).any { (it as? TextView)?.text?.toString() == "Read it. All good." }
        }
    }

    @Test
    fun replyIsSpokenByTheServerVoiceOnceTheServerHasOne() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        // On start the app asks /health for the server's voices and picks the first.
        waitFor("the voice to be chosen") {
            RuntimeEnvironment.getApplication().getSharedPreferences("jarvis", 0).getString("voice", null) == "server:bm_george"
        }
        val box = views(screen.findViewById(android.R.id.content)).first { it is android.widget.EditText } as android.widget.EditText
        box.setText("hello")
        views(screen.findViewById(android.R.id.content)).first { (it as? Button)?.text == "Send" }.performClick()
        waitFor("the server voice request") { hits.any { it == "/speak" } }
        val spoken = JSONObject(String(bodies["/speak"]!!))
        assertEquals("bm_george", spoken.getString("voice"))
        assertEquals("Read it. All good.", spoken.getString("text"))
        // Asks for compressed audio first; when it cannot be decoded, the same piece comes as WAV.
        waitFor("the WAV retry") { speakFormats.size >= 2 }
        assertEquals(listOf("opus", "wav"), speakFormats.take(2))
    }

    @Test
    fun aLongSentenceAfterAShortOneIsCutNotKeptWhole() {
        // The case from the VPS log: a 38-character opener, then one 184-character sentence.
        val text = "Here is a little fact about Salt Lake. " +
            "The Great Salt Lake is the largest saltwater lake in the Western Hemisphere, a remnant of " +
            "the prehistoric Lake Bonneville, and its salinity varies widely between the north and south arms. " +
            "It is shrinking."
        val pieces = ServerVoice.pieces(text)
        for (i in 1 until pieces.size) {
            assertTrue("piece $i (${pieces[i].length}) after ${pieces[i - 1].length}: $pieces",
                pieces[i].length <= maxOf(60, (pieces[i - 1].length * 2.0).toInt()) + 1)
        }
        assertEquals(text.replace(Regex("\\s+"), " ").trim(), pieces.joinToString(" "))
    }

    @Test
    fun stopSilencesTheVoiceInsteadOfGoingToJarvis() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val root = screen.findViewById<View>(android.R.id.content)
        val box = views(root).first { it is android.widget.EditText } as android.widget.EditText
        val send = views(root).first { (it as? Button)?.text == "Send" }
        for (word in listOf("Stop", "be quiet please", "Jarvis, stop talking.")) {
            box.setText(word)
            send.performClick()
        }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(300)
        assertTrue(hits.toString(), hits.none { it.startsWith("/chat") })
        assertEquals(3, views(root).count { (it as? TextView)?.text?.toString() == "Voice stopped." })

        box.setText("stop the timer at 5")   // a real request that starts with "stop"
        send.performClick()
        waitFor("that one to go to Jarvis") { hits.any { it.startsWith("/chat") } }
    }

    @Test
    fun theUsersPyramidsReplyHasNoOversizedPiece() {
        val text = "Egypt's pyramids began around 2630 BC, when King Djoser's architect Imhotep stacked six " +
            "bench-shaped mastabas of decreasing size at Saqqara to create the Step Pyramid \u2014 the world's " +
            "oldest monumental dressed-stone structure. The smooth-sided form arrived through trial and error " +
            "under Snefru: his Bent Pyramid at Dahshur visibly changes angle halfway up, likely a mid-construction " +
            "stability fix, which makes it the rare monument that displays its own design revision. Snefru's son " +
            "Khufu then built the Great Pyramid at Giza around 2560 BC \u2014 the last of the Seven Wonders of the " +
            "Ancient World still standing, and notably the oldest of the seven by some 2,000 years."
        val pieces = ServerVoice.pieces(text)
        assertTrue(pieces.first().length <= 60)
        for (i in 1 until pieces.size) {
            assertTrue("piece $i (${pieces[i].length}) after ${pieces[i - 1].length}: $pieces",
                pieces[i].length <= maxOf(60, (pieces[i - 1].length * 2.0).toInt()) + 1)
        }
        assertEquals(text.replace(Regex("\\s+"), " ").trim(), pieces.joinToString(" "))
    }

    @Test
    fun longRepliesAreSpokenInShortPieces() {
        val text = "First sentence here. " + "This is a much longer sentence that goes on for a while. ".repeat(12) +
            "See https://example.com/page for more."
        val pieces = ServerVoice.pieces(text)
        assertTrue("first piece is short so speech starts fast", pieces.first().length <= 60)
        assertTrue(pieces.first(), "First sentence here.".startsWith(pieces.first()) || pieces.first().startsWith("First sentence here."))
        assertTrue(pieces.size > 2)
        assertTrue(pieces.all { it.length <= 400 })
        // Each piece at most about twice the last, so the VPS has it ready in time.
        for (i in 1 until pieces.size) {
            assertTrue("piece $i: ${pieces[i].length} after ${pieces[i - 1].length}",
                pieces[i].length <= maxOf(60, (pieces[i - 1].length * 2.0).toInt()) + 1)
        }
        assertTrue(pieces.none { it.contains("http") })
    }
}
