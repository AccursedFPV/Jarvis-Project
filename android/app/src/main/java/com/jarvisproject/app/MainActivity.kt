package com.jarvisproject.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.text.util.Linkify
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

/**
 * One dark screen, like the web page: the conversation, a text box, and a big
 * talk button, plus a + button for photos and files. Speech goes through the
 * phone's own recognizer; replies are spoken by the server's voice (Kokoro on
 * the VPS) when it has one, otherwise by the phone's text-to-speech.
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var log: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var talk: Button
    // Two tabs: the chat, and the Work tab (time log as a week).
    private lateinit var chatPane: LinearLayout
    private lateinit var workTab: WorkTab
    private lateinit var chatTab: Button
    private lateinit var workTabButton: Button
    // Covers everything while the phone is locked: the chat must not be read
    // or used from the lock screen.
    private lateinit var lockCover: View

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var busy = false

    private lateinit var serverVoice: ServerVoice
    // Photos and files waiting to go out with the next message.
    private val pending = mutableListOf<Pending>()
    private lateinit var chips: LinearLayout
    private lateinit var chipsScroll: HorizontalScrollView
    private var cameraFile: File? = null

    private val bg = Color.parseColor("#0B0F17")
    private val panel = Color.parseColor("#121826")
    private val accent = Color.parseColor("#4DA3FF")
    private val textColor = Color.parseColor("#E6EAF2")
    private val dim = Color.parseColor("#8A94A6")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (showLastCrash()) return
        serverVoice = ServerVoice(this) { client() }
        setContentView(buildLayout())
        tts = TextToSpeech(this) { code ->
            ttsReady = code == TextToSpeech.SUCCESS
            if (ttsReady) applyVoice()
        }
        if (server().isBlank() || token().isBlank()) {
            showSettings(firstRun = true)
        } else {
            loadHistory()
            refreshServerVoices()
        }
    }

    private fun isLocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    override fun onResume() {
        super.onResume()
        // Jarvis never asks to be shown over the lock screen, but if Android
        // ever puts it there, nothing must be readable or usable.
        if (::lockCover.isInitialized) {
            lockCover.visibility = if (isLocked()) View.VISIBLE else View.GONE
        }
        // Punches told to Jarvis in the chat show up when the Work tab is back on screen.
        if (::workTab.isInitialized && workTab.view.visibility == View.VISIBLE && server().isNotBlank()) workTab.load()
    }

    /** If the app crashed last time, show what happened (once) before anything else. */
    private fun showLastCrash(): Boolean {
        val file = java.io.File(filesDir, JarvisApp.CRASH_FILE)
        val report = runCatching { file.readText() }.getOrNull() ?: return false
        file.delete()
        val text = TextView(this).apply {
            this.text = "Jarvis crashed last time. Screenshot this and send it to whoever is fixing it, then tap Continue.\n\n$report"
            setTextColor(textColor)
            textSize = 12f
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setTextIsSelectable(true)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            fitsSystemWindows = true
        }
        val scroller = ScrollView(this).apply { addView(text) }
        box.addView(scroller, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        box.addView(Button(this).apply {
            this.text = "Continue"
            setOnClickListener { recreate() }
        })
        setContentView(box)
        return true
    }

    override fun onDestroy() {
        if (::serverVoice.isInitialized) serverVoice.stop()
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ layout

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun smallButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(textColor)
        textSize = 14f
        background = rounded(bg, 18, Color.parseColor("#2A3346"))
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(36)
        minimumHeight = dp(36)
        setOnClickListener { onClick() }
    }

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            fitsSystemWindows = true
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val title = TextView(this).apply {
            text = "J A R V I S"
            setTextColor(textColor)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
        }
        status = TextView(this).apply {
            text = "ready"
            setTextColor(dim)
            textSize = 13f
            setPadding(dp(10), 0, 0, 0)
        }
        bar.addView(title)
        bar.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(smallButton("New") { newChat() })
        bar.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        bar.addView(smallButton("Settings") { showSettings(firstRun = false) })
        root.addView(bar)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(6))
        }
        chatTab = smallButton("Chat") { showTab(work = false) }
        workTabButton = smallButton("Work") { showTab(work = true) }
        tabs.addView(chatTab, LinearLayout.LayoutParams(0, dp(40), 1f))
        tabs.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        tabs.addView(workTabButton, LinearLayout.LayoutParams(0, dp(40), 1f))
        root.addView(tabs)
        chatPane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        scroll = ScrollView(this).apply { isFillViewport = true }
        log = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        scroll.addView(log)
        chatPane.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), 0)
        }
        chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(chips)
        }
        chatPane.addView(chipsScroll)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val attach = Button(this).apply {
            text = "+"
            textSize = 22f
            setTextColor(textColor)
            background = rounded(panel, 14, Color.parseColor("#2A3346"))
            setPadding(0, 0, 0, 0)
            setOnClickListener { showAttachMenu() }
        }
        row.addView(attach, LinearLayout.LayoutParams(dp(48), dp(48)))
        row.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        input = EditText(this).apply {
            hint = "Message Jarvis"
            setHintTextColor(dim)
            setTextColor(textColor)
            textSize = 16f
            background = rounded(panel, 14, Color.parseColor("#2A3346"))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, action, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_SEND || enter) { sendTyped(); true } else false
            }
        }
        val send = Button(this).apply {
            text = "Send"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(accent, 14)
            setOnClickListener { sendTyped() }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        row.addView(send, LinearLayout.LayoutParams(dp(80), dp(48)))
        chatPane.addView(row)

        talk = Button(this).apply {
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.WHITE)
            background = rounded(accent, 32)
            setOnClickListener { if (listening) stopListening() else startListening() }
        }
        talk.text = "Tap to talk"
        val talkParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64))
        talkParams.setMargins(dp(12), dp(4), dp(12), dp(14))
        chatPane.addView(talk, talkParams)

        workTab = WorkTab(this, { client() }, WorkTab.Colors(bg, panel, accent, textColor, dim, Color.parseColor("#2A3346")))
        val content = FrameLayout(this)
        content.addView(chatPane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        content.addView(workTab.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        showTab(work = false)
        lockCover = TextView(this).apply {
            text = "Unlock to use Jarvis"
            setTextColor(dim)
            textSize = 18f
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            isClickable = true   // swallow every touch meant for what is underneath
            isFocusable = true
            visibility = View.GONE
        }
        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        frame.addView(lockCover, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return frame
    }

    private fun bubble(text: String, mine: Boolean) {
        if (!mine) { replyBubble(text); return }
        val view = TextView(this).apply {
            this.text = text
            setTextColor(textColor)
            textSize = 16f
            setLineSpacing(0f, 1.15f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = if (mine) rounded(accent, 18) else rounded(panel, 18, Color.parseColor("#232B3B"))
            setTextIsSelectable(true)
            if (!mine) {
                autoLinkMask = Linkify.WEB_URLS
                setLinkTextColor(Color.parseColor("#8CC4FF"))
            }
        }
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        params.gravity = if (mine) Gravity.END else Gravity.START
        params.setMargins(if (mine) dp(48) else 0, dp(6), if (mine) 0 else dp(48), dp(6))
        log.addView(view, params)
        scrollDown()
    }

    private fun showTab(work: Boolean) {
        chatPane.visibility = if (work) View.GONE else View.VISIBLE
        workTab.view.visibility = if (work) View.VISIBLE else View.GONE
        chatTab.background = if (work) rounded(bg, 18, Color.parseColor("#2A3346")) else rounded(accent, 18)
        workTabButton.background = if (work) rounded(accent, 18) else rounded(bg, 18, Color.parseColor("#2A3346"))
        if (work && server().isNotBlank()) workTab.load()
    }

    /** Jarvis's reply, with its Markdown drawn: tables, bold, lists. */
    private fun replyBubble(text: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(panel, 18, Color.parseColor("#232B3B"))
        }
        for (part in Markdown.views(this, text, textColor, Color.parseColor("#8CC4FF"),
                Color.parseColor("#33415A"), resources.displayMetrics.density)) {
            box.addView(part)
        }
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        params.gravity = Gravity.START
        params.setMargins(0, dp(6), dp(24), dp(6))
        log.addView(box, params)
        scrollDown()
    }

    private fun addMeta(text: String) {
        val view = TextView(this).apply {
            this.text = text
            setTextColor(dim)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        log.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        scrollDown()
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    private fun setStatus(text: String) { status.text = text }

    // ----------------------------------------------------------------- settings

    private fun server(): String = prefs.getString("server", "") ?: ""
    private fun token(): String = prefs.getString("token", "") ?: ""
    private fun chatId(): String = prefs.getString("chat", "") ?: ""

    private fun showSettings(firstRun: Boolean) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val help = TextView(this).apply {
            text = "Paste the address you open Jarvis with in Chrome. If it has ?token= in it, the token is filled in for you."
            textSize = 14f
        }
        val address = EditText(this).apply {
            hint = "http://100.x.y.z:8787"
            setText(server())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val secret = EditText(this).apply {
            hint = "Server token"
            setText(token())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(help)
        box.addView(address)
        box.addView(secret)
        box.addView(Button(this).apply {
            text = "Voice: ${currentVoiceLabel()}"
            isAllCaps = false
            setOnClickListener { showVoicePicker() }
        })
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (firstRun) "Connect to your Jarvis" else "Settings")
            .setView(box)
            .setPositiveButton("Save and test", null)
            .setNegativeButton("Cancel", null)
            .setCancelable(!firstRun)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val (base, urlToken) = JarvisClient.parseAddress(address.text.toString())
                val tok = urlToken ?: secret.text.toString().trim()
                if (base.isBlank() || tok.isBlank()) {
                    Toast.makeText(this, "Need both the address and the token.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                prefs.edit().putString("server", base).putString("token", tok).apply()
                dialog.dismiss()
                testConnection()
            }
        }
        dialog.show()
    }

    private fun client() = JarvisClient(server(), token())

    // ------------------------------------------------------------------- voice
    // The phone's own voices, until the ElevenLabs voice is added on the server.

    /** English voices, British first, then the rest; installed ones before online-only. */
    private fun englishVoices(): List<android.speech.tts.Voice> {
        val all = runCatching { tts?.voices?.toList() }.getOrNull().orEmpty()
        return all.filter { it.locale.language == "en" }
            .sortedWith(compareBy(
                { if (it.locale.country == "GB") 0 else 1 },
                { it.locale.country },
                { if (it.isNetworkConnectionRequired) 1 else 0 },
                { it.name },
            ))
    }

    private fun voiceLabel(voice: android.speech.tts.Voice?): String {
        if (voice == null) return "phone default"
        // Google names look like en-gb-x-rjs-local: keep the short id.
        val id = voice.name.split("-").getOrNull(3) ?: voice.name
        val where = if (voice.isNetworkConnectionRequired) "online" else "offline"
        return "${voice.locale.displayCountry} $id ($where)"
    }

    /** Server voices the VPS offers (from /health), e.g. bm_george. Empty if none. */
    private fun serverVoices(): List<String> =
        (prefs.getString("server_voices", "") ?: "").split(",").filter { it.isNotBlank() }

    private fun refreshServerVoices() {
        Thread {
            val health = runCatching { client().health() }.getOrNull() ?: return@Thread
            val list = health.optJSONArray("voices")
            val voices = (0 until (list?.length() ?: 0)).map { list!!.getString(it) }
            prefs.edit().putString("server_voices", voices.joinToString(",")).apply()
            // First time the server has a voice: use it instead of the phone's.
            if (voices.isNotEmpty() && prefs.getString("voice", null) == null) {
                prefs.edit().putString("voice", SERVER_PREFIX + voices.first()).apply()
            }
        }.start()
    }

    private fun serverVoiceLabel(id: String): String =
        "Server: " + id.substringAfter('_').replaceFirstChar { it.uppercase() } +
            if (id.startsWith("b")) " (British)" else ""

    private fun currentVoiceLabel(): String {
        val saved = prefs.getString("voice", null)
        if (saved != null && saved.startsWith(SERVER_PREFIX)) return serverVoiceLabel(saved.removePrefix(SERVER_PREFIX))
        return voiceLabel(tts?.voice)
    }

    private fun applyVoice() {
        val engine = tts ?: return
        val saved = prefs.getString("voice", null)
        val voices = englishVoices()
        val chosen = voices.firstOrNull { it.name == saved }
            // Also the fallback when the server voice is chosen: a British male
            // phone voice if there is one (best guess at Google's ids).
            ?: voices.firstOrNull { it.locale.country == "GB" && !it.isNetworkConnectionRequired && (it.name.contains("rjs") || it.name.contains("gbd")) }
        if (chosen != null) engine.voice = chosen else engine.language = Locale.UK
    }

    private fun showVoicePicker() {
        val engine = tts
        val phone = if (engine != null && ttsReady) englishVoices() else emptyList()
        val server = serverVoices()
        if (phone.isEmpty() && server.isEmpty()) {
            Toast.makeText(this, "No voices available yet. Try again in a moment.", Toast.LENGTH_LONG).show()
            return
        }
        val keys = server.map { SERVER_PREFIX + it } + phone.map { it.name }
        val labels = server.map { serverVoiceLabel(it) } + phone.map { "Phone: " + voiceLabel(it) }
        val before = engine?.voice
        var picked = keys.indexOf(prefs.getString("voice", null))
        val sample = "Good evening. Jarvis, at your service."
        AlertDialog.Builder(this)
            .setTitle("Pick a voice (tap to hear it)")
            .setSingleChoiceItems(labels.toTypedArray(), picked) { _, which ->
                picked = which
                stopSpeaking()
                val key = keys[which]
                if (key.startsWith(SERVER_PREFIX)) {
                    serverVoice.speak(sample, key.removePrefix(SERVER_PREFIX)) { why ->
                        ui.post { Toast.makeText(this, "Server voice: $why", Toast.LENGTH_LONG).show() }
                    }
                } else {
                    engine?.voice = phone[which - server.size]
                    engine?.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "voice-sample")
                }
            }
            .setPositiveButton("Use this") { _, _ ->
                if (picked >= 0) {
                    prefs.edit().putString("voice", keys[picked]).apply()
                    addMeta("Voice: ${labels[picked]}")
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                stopSpeaking()
                if (before != null) engine?.voice = before
            }
            .show()
    }

    private fun testConnection() {
        setStatus("checking...")
        Thread {
            val result = runCatching { client().health() }
            ui.post {
                result.onSuccess { h ->
                    setStatus("ready")
                    addMeta("Connected: version ${h.optString("version")}, ${h.optString("brain")}, voice: ${h.optString("voice", "phone")}")
                    refreshServerVoices()
                }.onFailure { e ->
                    setStatus("not connected")
                    addMeta("Could not reach Jarvis: ${e.message}. Is Tailscale on?")
                }
            }
        }.start()
    }

    // --------------------------------------------------------------- talking

    private fun sendTyped() {
        val text = input.text.toString().trim()
        if (text.isEmpty() && pending.isEmpty()) return
        input.setText("")
        ask(text)
    }

    /** "Stop", "quiet", "stop talking"...: silence the voice here, don't send it to Jarvis. */
    private fun isHush(text: String): Boolean = HUSH.matches(text.trim().lowercase())

    private fun ask(typed: String) {
        if (pending.isEmpty() && isHush(typed)) {
            stopSpeaking()
            addMeta("Voice stopped.")
            return
        }
        if (isLocked()) {
            lockCover.visibility = View.VISIBLE
            return
        }
        if (busy) {
            Toast.makeText(this, "Still on the last one.", Toast.LENGTH_SHORT).show()
            return
        }
        if (server().isBlank() || token().isBlank()) { showSettings(firstRun = true); return }
        stopSpeaking()
        busy = true
        val attached = pending.toList()
        pending.clear()
        renderChips()
        val text = typed.ifBlank {
            if (attached.any { it.image }) "What do you make of this?" else "Take a look at this."
        }
        bubble(text + attached.joinToString("") { "\n" + (if (it.image) "[photo] " else "[file] ") + it.name }, mine = true)
        setStatus(if (attached.isEmpty()) "thinking..." else "uploading...")
        val started = System.currentTimeMillis()
        Thread {
            val result = runCatching {
                val uploaded = attached.map { item ->
                    val (name, bytes) = Attachments.read(contentResolver, item)
                    client().upload(name, bytes)
                }
                if (attached.isNotEmpty()) ui.post { setStatus("thinking...") }
                client().ask(text, chatId(), uploaded)
            }
            ui.post {
                busy = false
                result.onSuccess { reply ->
                    if (reply.chatId.isNotBlank()) prefs.edit().putString("chat", reply.chatId).apply()
                    val seconds = (System.currentTimeMillis() - started) / 1000
                    addMeta("Worked for ${seconds}s")
                    val answer = reply.text.ifBlank { "(empty reply)" }
                    bubble(answer, mine = false)
                    speak(answer)
                    setStatus("ready")
                }.onFailure { e ->
                    setStatus("error")
                    addMeta("Failed: ${e.message ?: e.javaClass.simpleName}")
                    // Keep the attachments so a retry does not mean picking them again.
                    if (attached.isNotEmpty() && pending.isEmpty()) {
                        pending.addAll(attached)
                        renderChips()
                    }
                }
            }
        }.start()
    }

    /** New: a fresh topic for Jarvis. Everything said before stays on screen. */
    private fun newChat() {
        stopSpeaking()
        Thread {
            val result = runCatching { client().newChat() }
            ui.post {
                result.onSuccess { id ->
                    prefs.edit().putString("chat", id).apply()
                    divider("New conversation  ·  " + whenLabel(System.currentTimeMillis() / 1000.0))
                }.onFailure { e ->
                    prefs.edit().putString("chat", "").apply()
                    addMeta("New conversation started here, but the server said: ${e.message}")
                }
            }
        }.start()
    }

    // ----------------------------------------------------------------- history
    // Every message ever sent, from every conversation, as one scroll.

    private var historyCursor = ""
    private var earlierButton: Button? = null

    private fun whenLabel(epochSeconds: Double): String =
        java.text.SimpleDateFormat("EEE MMM d  ·  h:mm a", java.util.Locale.US).format(java.util.Date((epochSeconds * 1000).toLong()))

    private fun divider(text: String, at: Int = -1) {
        val view = TextView(this).apply {
            this.text = text
            setTextColor(dim)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(6))
        }
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        if (at >= 0) log.addView(view, at, params) else { log.addView(view, params); scrollDown() }
    }

    /** The views for one page of history, oldest first. */
    private fun historyViews(messages: org.json.JSONArray): List<View> {
        val before = log.childCount
        for (i in 0 until messages.length()) {
            val m = messages.getJSONObject(i)
            if (m.optBoolean("first_in_chat")) divider(whenLabel(m.optDouble("chat_started", m.optDouble("at"))))
            val files = m.optJSONArray("files")
            val names = (0 until (files?.length() ?: 0)).joinToString("") { "\n[file] " + files!!.getString(it) }
            bubble(m.optString("text") + names, mine = m.optString("role") == "user")
        }
        // Take them back out so the caller decides where they go.
        val added = (before until log.childCount).map { log.getChildAt(it) }
        for (v in added) log.removeView(v)
        return added
    }

    private fun loadHistory() {
        Thread {
            val result = runCatching { client().history() }
            ui.post {
                log.removeAllViews()
                result.onSuccess { page ->
                    val messages = page.optJSONArray("messages") ?: org.json.JSONArray()
                    if (messages.length() == 0) {
                        addMeta("Ask me anything.")
                        return@onSuccess
                    }
                    historyCursor = page.optString("cursor")
                    if (page.optBoolean("more")) showEarlierButton()
                    for (v in historyViews(messages)) log.addView(v)
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }.onFailure {
                    addMeta("Ask me anything.  (Could not load earlier messages: ${it.message})")
                }
            }
        }.start()
    }

    private fun showEarlierButton() {
        val button = smallButton("Load earlier messages") { loadEarlier() }
        earlierButton = button
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36))
        params.gravity = Gravity.CENTER_HORIZONTAL
        params.setMargins(0, dp(4), 0, dp(4))
        log.addView(button, 0, params)
    }

    private fun loadEarlier() {
        val button = earlierButton ?: return
        if (historyCursor.isEmpty()) return
        button.isEnabled = false
        button.text = "Loading..."
        Thread {
            val result = runCatching { client().history(historyCursor) }
            ui.post {
                result.onSuccess { page ->
                    // Keep what is on screen where it is while older messages go above it.
                    val heightBefore = log.height
                    val scrollBefore = scroll.scrollY
                    log.removeView(button)
                    earlierButton = null
                    val views = historyViews(page.optJSONArray("messages") ?: org.json.JSONArray())
                    for ((i, v) in views.withIndex()) log.addView(v, i)
                    historyCursor = page.optString("cursor")
                    if (page.optBoolean("more")) showEarlierButton()
                    log.post { scroll.scrollTo(0, scrollBefore + (log.height - heightBefore)) }
                }.onFailure {
                    button.isEnabled = true
                    button.text = "Load earlier messages"
                    Toast.makeText(this, "Could not load: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun stopSpeaking() {
        tts?.stop()
        if (::serverVoice.isInitialized) serverVoice.stop()
    }

    private fun speak(text: String) {
        val saved = prefs.getString("voice", null)
        if (saved != null && saved.startsWith(SERVER_PREFIX) && serverVoices().isNotEmpty()) {
            serverVoice.speak(Markdown.spoken(text), saved.removePrefix(SERVER_PREFIX)) { why ->
                ui.post {
                    addMeta("Server voice unavailable ($why), using the phone's.")
                    phoneSpeak(text)
                }
            }
            return
        }
        phoneSpeak(text)
    }

    private fun phoneSpeak(text: String) {
        if (!ttsReady) return
        tts?.speak(Markdown.spoken(text), TextToSpeech.QUEUE_FLUSH, null, "jarvis-reply")
    }


    // -------------------------------------------------------------- attachments

    private fun showAttachMenu() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("Take a photo", "Choose photos", "Choose a file")) { _, which ->
                when (which) {
                    0 -> takePhoto()
                    1 -> choosePhotos()
                    else -> chooseFiles()
                }
            }
            .show()
    }

    private fun takePhoto() {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
        cameraFile = file
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivityForResult(intent, REQ_CAMERA) }
            .onFailure { addMeta("No camera app found.") }
    }

    private fun choosePhotos() {
        val intent = if (Build.VERSION.SDK_INT >= 33) {
            Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 5)
        } else {
            Intent(Intent.ACTION_GET_CONTENT).setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        runCatching { startActivityForResult(intent, REQ_PHOTOS) }
            .onFailure { addMeta("No photo picker found.") }
    }

    private fun chooseFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        runCatching { startActivityForResult(intent, REQ_FILES) }
            .onFailure { addMeta("No file picker found.") }
    }

    @Deprecated("Activity result API, kept to avoid extra libraries")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_CAMERA -> cameraFile?.takeIf { it.length() > 0 }?.let { file ->
                addPending(Uri.fromFile(file), file.name, image = true)
            }
            REQ_PHOTOS, REQ_FILES -> {
                val uris = mutableListOf<Uri>()
                data?.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
                if (uris.isEmpty()) data?.data?.let { uris.add(it) }
                for (uri in uris) {
                    val name = Attachments.displayName(contentResolver, uri, "attachment")
                    addPending(uri, name, requestCode == REQ_PHOTOS || Attachments.isImage(contentResolver, uri, name))
                }
            }
        }
    }

    private fun addPending(uri: Uri, name: String, image: Boolean) {
        if (pending.size >= 10) {
            Toast.makeText(this, "Up to 10 attachments per message.", Toast.LENGTH_SHORT).show()
            return
        }
        pending.add(Pending(uri, name, image))
        renderChips()
    }

    private fun renderChips() {
        chips.removeAllViews()
        for (item in pending.toList()) {
            val chip = TextView(this).apply {
                text = (if (item.image) "Photo: " else "File: ") + item.name.take(24) + "  x"
                setTextColor(textColor)
                textSize = 13f
                background = rounded(panel, 14, Color.parseColor("#2A3346"))
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { pending.remove(item); renderChips() }
            }
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            params.setMargins(0, 0, dp(6), 0)
            chips.addView(chip, params)
        }
        chipsScroll.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- listening

    private fun startListening() {
        if (listening) return
        if (isLocked()) {
            lockCover.visibility = View.VISIBLE
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            addMeta("This phone has no speech recognizer available.")
            return
        }
        stopSpeaking()
        // Name Google's recognizer outright: once Jarvis is the assistant, the
        // phone's default recognizer is our pass-through one.
        val rec = recognizer ?: (Recognizers.pick(this)?.let { SpeechRecognizer.createSpeechRecognizer(this, it) }
            ?: SpeechRecognizer.createSpeechRecognizer(this)).also { recognizer = it }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { setStatus("listening...") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { setStatus("...") }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                val words = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!words.isNullOrBlank()) setStatus(words)
            }
            override fun onResults(results: Bundle?) {
                setListening(false)
                val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (words.isNullOrBlank()) setStatus("ready") else ask(words)
            }
            override fun onError(error: Int) {
                setListening(false)
                setStatus(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "didn't catch that"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "microphone not allowed"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "speech service offline"
                        else -> "ready"
                    }
                )
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        }
        setListening(true)
        rec.startListening(intent)
    }

    private fun stopListening() {
        recognizer?.stopListening()
        setListening(false)
    }

    private fun setListening(on: Boolean) {
        listening = on
        talk.text = if (on) "Listening... tap to stop" else "Tap to talk"
        talk.background = rounded(if (on) Color.parseColor("#E5484D") else accent, 32)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startListening()
            else addMeta("Microphone permission is needed to talk. You can still type.")
        }
    }

    companion object {
        private const val REQ_MIC = 7
        private const val REQ_CAMERA = 11
        private const val REQ_PHOTOS = 12
        private const val REQ_FILES = 13
        private const val SERVER_PREFIX = "server:"
        private val HUSH = Regex(
            "^(jarvis[, ]+)?(stop( talking| speaking| it| that)?|quiet|be quiet|shut up|shush|hush|silence|" +
                "enough|that's enough|thats enough|ok stop|okay stop)( please)?[.!]*$"
        )
    }
}
