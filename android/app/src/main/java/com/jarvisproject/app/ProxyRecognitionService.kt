package com.jarvisproject.app

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Android requires a digital assistant to supply a speech recognizer, and
 * makes it the phone's default once the assistant is chosen. Ours passes every
 * request straight to Google's, so voice input in other apps keeps working.
 */
class ProxyRecognitionService : RecognitionService() {
    private var inner: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        val target = Recognizers.pick(this)
        if (target == null) {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        inner?.destroy()
        inner = SpeechRecognizer.createSpeechRecognizer(this, target).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = listener.readyForSpeech(params ?: Bundle())
                override fun onBeginningOfSpeech() = listener.beginningOfSpeech()
                override fun onRmsChanged(rmsdB: Float) = listener.rmsChanged(rmsdB)
                override fun onBufferReceived(buffer: ByteArray?) { if (buffer != null) listener.bufferReceived(buffer) }
                override fun onEndOfSpeech() = listener.endOfSpeech()
                override fun onError(error: Int) = listener.error(error)
                override fun onResults(results: Bundle?) = listener.results(results ?: Bundle())
                override fun onPartialResults(partialResults: Bundle?) = listener.partialResults(partialResults ?: Bundle())
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(recognizerIntent)
        }
    }

    override fun onStopListening(listener: Callback) { inner?.stopListening() }

    override fun onCancel(listener: Callback) { inner?.cancel() }

    override fun onDestroy() {
        inner?.destroy()
        inner = null
        super.onDestroy()
    }
}
