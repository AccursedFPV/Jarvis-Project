package com.jarvisproject.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Plays a reply in the server's voice (Kokoro on the VPS) as one continuous
 * stream. The text is cut into pieces that grow slowly in size: the first is
 * short so speech starts fast, and each next one is only a little longer than
 * the last, so the server (about 1.2x real time on the VPS) has it ready
 * before the one playing ends. All pieces go into one AudioTrack, so there is
 * no gap where one file stops and the next starts.
 */
class ServerVoice(
    @Suppress("unused") private val context: Context,
    private val client: () -> JarvisClient,
) {
    @Volatile private var generation = 0
    // Ask for compressed audio (Ogg Opus, ~10x smaller than WAV): over the
    // long mobile path to the VPS, WAV arrived barely faster than it plays,
    // which was the pause between sentences. If this phone cannot decode it,
    // fall back to WAV for good.
    @Volatile private var useOpus = true
    @Volatile private var track: AudioTrack? = null

    fun stop() {
        generation++
        val t = track
        track = null
        if (t != null) {
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.release() }
        }
    }

    /** Speak [text] with server voice [voice]. [onFail] runs (once) if the first piece cannot be made. */
    fun speak(text: String, voice: String, onFail: (String) -> Unit) {
        stop()
        val gen = generation
        val pieces = pieces(text)
        if (pieces.isEmpty()) return
        val ready = LinkedBlockingQueue<Any>()   // Pcm per piece, then END
        Thread {
            for ((i, piece) in pieces.withIndex()) {
                if (gen != generation) break
                try {
                    ready.put(fetch(piece, voice))
                } catch (e: Exception) {
                    if (i == 0) onFail(e.message ?: e.javaClass.simpleName)
                    break
                }
            }
            ready.put(END)
        }.start()
        Thread { play(ready, gen) }.start()
    }

    internal class Pcm(val rate: Int, val channels: Int, val data: ByteArray)

    private fun fetch(piece: String, voice: String): Pcm {
        if (useOpus) {
            val bytes = client().speak(piece, voice, "opus")
            val pcm = if (isOgg(bytes)) runCatching { decodeOgg(bytes) }.getOrNull() else null
            if (pcm != null && pcm.data.isNotEmpty()) return pcm
            useOpus = false  // the server or this phone cannot do Opus: WAV from now on
            if (!isOgg(bytes) && bytes.size > 44) return wav(bytes)
        }
        return wav(client().speak(piece, voice, "wav"))
    }

    private fun play(ready: LinkedBlockingQueue<Any>, gen: Int) {
        var out: AudioTrack? = null
        var frames = 0L
        try {
            while (gen == generation) {
                val next = ready.poll(90, TimeUnit.SECONDS) ?: break
                if (next === END || gen != generation) break
                val pcm = next as Pcm
                if (pcm.data.isEmpty()) continue
                if (out != null && (pcm.rate != out.sampleRate || pcm.channels != out.channelCount)) {
                    // A different format (Opus fell back to WAV): finish, then reopen at the new rate.
                    val until = System.currentTimeMillis() + 5_000
                    while (gen == generation && out.playbackHeadPosition < frames && System.currentTimeMillis() < until) Thread.sleep(20)
                    runCatching { out.release() }
                    if (track === out) track = null
                    out = null
                    frames = 0L
                }
                if (out == null) {
                    out = openTrack(pcm.rate, pcm.channels) ?: break
                    if (gen != generation) break
                    track = out
                    out.play()
                }
                var offset = 0
                while (offset < pcm.data.size && gen == generation) {
                    val n = out.write(pcm.data, offset, minOf(8192, pcm.data.size - offset))
                    if (n <= 0) break
                    offset += n
                }
                frames += pcm.data.size / (2 * pcm.channels)
            }
            // Let the last of it play out before letting go of the track.
            val t = out
            if (t != null && gen == generation) {
                val until = System.currentTimeMillis() + 5_000
                while (gen == generation && t.playbackHeadPosition < frames && System.currentTimeMillis() < until) {
                    Thread.sleep(50)
                }
            }
        } catch (e: Exception) {
            // Speech is best effort; the reply is on screen either way.
        } finally {
            val t = out
            if (t != null && track === t) track = null
            if (t != null) runCatching { t.release() }
        }
    }

    private fun openTrack(rate: Int, channels: Int): AudioTrack? = runCatching {
        val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(mask)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, rate * 2 * channels / 2))  // ~0.5 s
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }.getOrNull()

    companion object {
        private val END = Any()

        // The VPS (CPX22) voices at ~4x real time, measured: the next piece is
        // ready in time if it is at most a few times longer than the one
        // playing. A short first piece makes speech start sooner.
        private const val FIRST = 60
        private const val MIN = 60
        private const val MAX = 360
        private const val GROWTH = 2.0

        internal fun isOgg(bytes: ByteArray) =
            bytes.size > 4 && bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() &&
                bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()

        /** Decode Ogg Opus to 16-bit PCM with the phone's own decoder. */
        internal fun decodeOgg(bytes: ByteArray): Pcm {
            val extractor = MediaExtractor()
            extractor.setDataSource(object : MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position >= bytes.size) return -1
                    val n = minOf(size.toLong(), bytes.size - position).toInt()
                    System.arraycopy(bytes, position.toInt(), buffer, offset, n)
                    return n
                }
                override fun getSize(): Long = bytes.size.toLong()
                override fun close() {}
            })
            var codec: MediaCodec? = null
            try {
                val track = (0 until extractor.trackCount).first {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                codec = decoder
                decoder.configure(format, null, null, 0)
                decoder.start()
                val out = ByteArrayOutputStream()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                val until = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < until) {
                    if (!inputDone) {
                        val i = decoder.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                            if (n < 0) {
                                decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val o = decoder.dequeueOutputBuffer(info, 10_000)
                    if (o >= 0) {
                        val buf = decoder.getOutputBuffer(o)!!
                        val chunk = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(chunk)
                        out.write(chunk)
                        decoder.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
                return Pcm(rate, channels, out.toByteArray())
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                extractor.release()
            }
        }

        /** The 16-bit PCM inside a WAV file (what the server's /speak returns). */
        internal fun wav(bytes: ByteArray): Pcm {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var rate = 24_000
            var channels = 1
            var pos = 12  // after "RIFF....WAVE"
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val size = b.getInt(pos + 4)
                val body = pos + 8
                if (id == "fmt ") {
                    channels = b.getShort(body + 2).toInt()
                    rate = b.getInt(body + 4)
                } else if (id == "data") {
                    val end = minOf(bytes.size, body + maxOf(0, size))
                    return Pcm(rate, channels, bytes.copyOfRange(body, end))
                }
                pos = body + size + (size and 1)
            }
            return Pcm(rate, channels, ByteArray(0))
        }

        /**
         * Sentences grouped into pieces that grow: the first at most ~60
         * characters (cut at a comma if need be) so speech starts fast, each
         * next one at most ~2x the previous (at least 60), up to 360.
         */
        fun pieces(text: String): List<String> {
            val clean = text.replace(Regex("https?://\\S+"), "")
                .replace(Regex("[*_#`>|]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.isEmpty()) return emptyList()
            val pending = ArrayDeque(Regex("(?<=[.!?])\\s+").split(clean).filter { it.isNotBlank() })
            val out = mutableListOf<String>()
            val current = StringBuilder()
            var limit = FIRST
            while (pending.isNotEmpty()) {
                var sentence = pending.removeFirst()
                val room = if (current.isEmpty()) limit else limit - current.length - 1
                if (sentence.length > room) {
                    if (current.isNotEmpty()) {
                        // Finish this piece; the sentence starts the next one.
                        pending.addFirst(sentence)
                        out.add(current.toString())
                        limit = minOf(MAX, maxOf(MIN, (current.length * GROWTH).toInt()))
                        current.clear()
                        continue
                    }
                    // A sentence longer than a whole piece: cut it where a
                    // speaker would pause (comma, semicolon, colon, dash), or
                    // between words, so no piece outgrows the one before.
                    val (head, tail) = cut(sentence, limit)
                    sentence = head
                    if (tail.isNotEmpty()) pending.addFirst(tail)
                }
                if (current.isNotEmpty()) current.append(' ')
                current.append(sentence)
            }
            if (current.isNotEmpty()) out.add(current.toString())
            return out
        }

        private fun cut(sentence: String, limit: Int): Pair<String, String> {
            val window = sentence.substring(0, minOf(limit, sentence.length))
            val pause = Regex("[,;:\u2014\u2013]\\s|\\s-\\s").findAll(window).lastOrNull()
            val at = when {
                pause != null && pause.range.first >= limit / 3 -> pause.range.first + 1
                else -> window.lastIndexOf(' ').takeIf { it >= limit / 3 } ?: limit
            }
            return sentence.substring(0, at).trim() to sentence.substring(at).trim()
        }
    }
}
