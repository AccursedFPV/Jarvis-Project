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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * One dark screen, like the web page: the conversation, a text box, and a big
 * talk button. Speech goes through the phone's own recognizer; replies are
 * spoken with the phone's text-to-speech (a better voice comes later).
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var log: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var talk: Button
    // Covers everything while the phone is locked: the chat must not be read
    // or used from the lock screen.
    private lateinit var lockCover: View

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var busy = false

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
        setContentView(buildLayout())
        tts = TextToSpeech(this) { code ->
            ttsReady = code == TextToSpeech.SUCCESS
            if (ttsReady) applyVoice()
        }
        if (server().isBlank() || token().isBlank()) {
            showSettings(firstRun = true)
        } else {
            addMeta("Ask me anything.")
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

        scroll = ScrollView(this).apply { isFillViewport = true }
        log = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        scroll.addView(log)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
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
        root.addView(row)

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
        root.addView(talk, talkParams)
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
            text = "Voice: ${voiceLabel(tts?.voice)}"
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

    private fun applyVoice() {
        val engine = tts ?: return
        val saved = prefs.getString("voice", null)
        val voices = englishVoices()
        val chosen = voices.firstOrNull { it.name == saved }
            // First run: try a British male voice. These ids are my best guess at
            // Google's male British voices; the picker in Settings is the real fix.
            ?: voices.firstOrNull { it.locale.country == "GB" && !it.isNetworkConnectionRequired && (it.name.contains("rjs") || it.name.contains("gbd")) }
        if (chosen != null) engine.voice = chosen else engine.language = Locale.UK
    }

    private fun showVoicePicker() {
        val engine = tts
        val voices = englishVoices()
        if (engine == null || !ttsReady || voices.isEmpty()) {
            Toast.makeText(this, "No voices available yet. Try again in a moment.", Toast.LENGTH_LONG).show()
            return
        }
        val before = engine.voice
        var picked = voices.indexOfFirst { it.name == before?.name }
        AlertDialog.Builder(this)
            .setTitle("Pick a voice (tap to hear it)")
            .setSingleChoiceItems(voices.map { voiceLabel(it) }.toTypedArray(), picked) { _, which ->
                picked = which
                engine.voice = voices[which]
                engine.speak("Good evening. Jarvis, at your service.", TextToSpeech.QUEUE_FLUSH, null, "voice-sample")
            }
            .setPositiveButton("Use this") { _, _ ->
                if (picked >= 0) {
                    prefs.edit().putString("voice", voices[picked].name).apply()
                    addMeta("Voice: ${voiceLabel(voices[picked])}")
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                engine.stop()
                if (before != null) engine.voice = before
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
                    addMeta("Connected: version ${h.optString("version")}, ${h.optString("brain")}")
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
        if (text.isEmpty()) return
        input.setText("")
        ask(text)
    }

    private fun ask(text: String) {
        if (isLocked()) {
            lockCover.visibility = View.VISIBLE
            return
        }
        if (busy) {
            Toast.makeText(this, "Still on the last one.", Toast.LENGTH_SHORT).show()
            return
        }
        if (server().isBlank() || token().isBlank()) { showSettings(firstRun = true); return }
        tts?.stop()
        busy = true
        bubble(text, mine = true)
        setStatus("thinking...")
        val started = System.currentTimeMillis()
        Thread {
            val result = runCatching { client().ask(text, chatId()) }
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
                }
            }
        }.start()
    }

    private fun newChat() {
        tts?.stop()
        Thread {
            val result = runCatching { client().newChat() }
            ui.post {
                log.removeAllViews()
                result.onSuccess { id ->
                    prefs.edit().putString("chat", id).apply()
                    addMeta("Ask me anything.")
                }.onFailure { e ->
                    prefs.edit().putString("chat", "").apply()
                    addMeta("New chat started here, but the server said: ${e.message}")
                }
            }
        }.start()
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        // Links and markdown read badly out loud.
        val spoken = text.replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*_#`>]"), "")
            .replace("Learned:", ". Learned:")
        tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "jarvis-reply")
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
        tts?.stop()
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
    }
}
