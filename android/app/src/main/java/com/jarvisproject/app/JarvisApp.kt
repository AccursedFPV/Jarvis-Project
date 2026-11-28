package com.jarvisproject.app

import android.app.Application
import java.io.File

/**
 * Keeps the last crash so the app can show it on the next launch: there is no
 * PC here to read the phone's logs, so a screenshot of this is the bug report.
 */
class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(filesDir, CRASH_FILE).writeText(
                    "Thread: ${thread.name}\n\n" + android.util.Log.getStackTraceString(error).take(6000)
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        const val CRASH_FILE = "last-crash.txt"
    }
}
