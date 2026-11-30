package com.jarvisproject.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WavTest {
    @Test
    fun readsTheServersWavFormat() {
        // A real reply from Kokoro (24 kHz, mono, 16-bit), as /speak sends it.
        val bytes = javaClass.classLoader!!.getResourceAsStream("george.wav")!!.readBytes()
        val pcm = ServerVoice.wav(bytes)
        assertEquals(24_000, pcm.rate)
        assertEquals(1, pcm.channels)
        val seconds = pcm.data.size / 2.0 / pcm.rate
        assertTrue("about 10.7 s of speech, got $seconds", seconds in 10.0..11.5)
        assertEquals(0, pcm.data.size % 2)
    }
}
