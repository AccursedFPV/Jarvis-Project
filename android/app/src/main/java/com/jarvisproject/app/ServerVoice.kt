package com.jarvisproject.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Plays a reply in the server's voice (Kokoro on the VPS). The text is split
 * into short pieces: the first plays as soon as it is ready while the next
 * ones are made, so speech starts in a couple of seconds even for long replies.
 */
class ServerVoice(
    private val context: Context,
    private val client: () -> JarvisClient,
) {
    @Volatile private var generation = 0
    @Volatile private var player: MediaPlayer? = null

    fun stop() {
        generation++
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
    }

    /** Speak [text] with server voice [voice]. [onFail] runs (once) if the first piece cannot be made. */
    fun speak(text: String, voice: String, onFail: (String) -> Unit) {
        stop()
        val gen = generation
        val pieces = pieces(text)
        if (pieces.isEmpty()) return
        val ready = LinkedBlockingQueue<Any>()   // File per piece, then END
        Thread {
            for ((i, piece) in pieces.withIndex()) {
                if (gen != generation) break
                val file = File(context.cacheDir, "voice-$gen-$i.wav")
                try {
                    file.writeBytes(client().speak(piece, voice))
                    ready.put(file)
                } catch (e: Exception) {
                    if (i == 0) onFail(e.message ?: e.javaClass.simpleName)
                    break
                }
            }
            ready.put(END)
        }.start()
        Thread {
            while (gen == generation) {
                val next = ready.poll(90, TimeUnit.SECONDS) ?: break
                if (next === END || gen != generation) break
                val file = next as File
                play(file, gen)
                file.delete()
            }
        }.start()
    }

    private fun play(file: File, gen: Int) {
        val done = CountDownLatch(1)
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { done.countDown() }
            mp.setOnErrorListener { _, _, _ -> done.countDown(); true }
            mp.prepare()
            if (gen != generation) return
            player = mp
            mp.start()
            // Wait for the piece to finish, waking early if stopped.
            while (!done.await(200, TimeUnit.MILLISECONDS)) {
                if (gen != generation) break
            }
        } catch (e: Exception) {
            // A bad piece is skipped; the rest still play.
        } finally {
            if (player === mp) player = null
            runCatching { mp.release() }
        }
    }

    companion object {
        private val END = Any()

        /** Sentences grouped into pieces; the first is kept short so speech starts sooner. */
        fun pieces(text: String): List<String> {
            val clean = text.replace(Regex("https?://\\S+"), "")
                .replace(Regex("[*_#`>|]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.isEmpty()) return emptyList()
            val sentences = Regex("(?<=[.!?])\\s+").split(clean).filter { it.isNotBlank() }
            val out = mutableListOf<String>()
            val current = StringBuilder()
            for (sentence in sentences) {
                val limit = if (out.isEmpty()) 140 else 320
                if (current.isNotEmpty() && current.length + sentence.length + 1 > limit) {
                    out.add(current.toString())
                    current.clear()
                }
                if (current.isNotEmpty()) current.append(' ')
                current.append(sentence)
            }
            if (current.isNotEmpty()) out.add(current.toString())
            return out
        }
    }
}
