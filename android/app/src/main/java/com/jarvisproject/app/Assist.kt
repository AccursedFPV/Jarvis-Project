package com.jarvisproject.app

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService

/**
 * Jarvis as the phone's digital assistant. Android starts this service when
 * Jarvis is chosen in Settings; holding the power button then shows a session,
 * which opens the app (or, on a locked phone, opens it once unlocked).
 */
class AssistService : VoiceInteractionService() {
    // Android keeps this service running while Jarvis is the assistant, so
    // it is what notices the phone being unlocked.
    private var relauncher: UnlockRelauncher? = null

    override fun onReady() {
        super.onReady()
        relauncher = UnlockRelauncher(this).also { it.register() }
    }

    override fun onShutdown() {
        relauncher?.unregister()
        relauncher = null
        super.onShutdown()
    }
}

class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

class AssistSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            // Nothing is shown on the lock screen: Jarvis can run commands on
            // the server. Open it as soon as the owner unlocks instead.
            UnlockWatch.arm()
        } else {
            // A normal launch, exactly like tapping the icon. (startAssistantActivity
            // puts the screen in a special assistant window that Android hides
            // with the session, which can leave the app impossible to reopen.)
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        }
        // The app is the interface; this session has nothing of its own to show.
        hide()
    }
}

/** Which speech recognizer to use, never our own pass-through one. */
object Recognizers {
    private val preferred = listOf(
        "com.google.android.googlequicksearchbox", // the Google app
        "com.google.android.tts",                  // Speech Services by Google
        "com.google.android.as",                   // Pixel on-device services
    )

    fun pick(context: Context): ComponentName? {
        val found = context.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != context.packageName }
        for (pkg in preferred) found.firstOrNull { it.packageName == pkg }?.let { return it }
        return found.firstOrNull()
    }
}
