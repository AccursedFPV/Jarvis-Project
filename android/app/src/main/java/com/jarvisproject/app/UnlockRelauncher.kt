package com.jarvisproject.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock

/**
 * Brings Jarvis back after the phone is unlocked, when the power button was
 * held while it was locked. Android's own unlock callback is not reliable for
 * this (after unlock the app can end up behind the home screen), so this
 * listens for the system's "user present" signal instead.
 */
object UnlockWatch {
    private const val WINDOW_MS = 60_000L

    @Volatile private var listenUntil = 0L

    /** The power button was held on a locked phone: listen once it is unlocked. */
    fun arm() { listenUntil = SystemClock.elapsedRealtime() + WINDOW_MS }

    fun disarm() { listenUntil = 0L }

    /** True once, if armed and not expired. */
    fun take(): Boolean {
        val armed = listenUntil != 0L && SystemClock.elapsedRealtime() <= listenUntil
        listenUntil = 0L
        return armed
    }
}

class UnlockRelauncher(private val context: Context) : BroadcastReceiver() {
    private var registered = false

    fun register() {
        if (registered) return
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(this, filter)
        }
        registered = true
    }

    fun unregister() {
        if (!registered) return
        runCatching { context.unregisterReceiver(this) }
        registered = false
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_USER_PRESENT || !UnlockWatch.take()) return
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(MainActivity.EXTRA_LISTEN, true)
        )
    }
}
