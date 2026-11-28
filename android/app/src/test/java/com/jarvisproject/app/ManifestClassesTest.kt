package com.jarvisproject.app

import android.content.pm.PackageManager
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Every screen and service the manifest names must exist in the code. A
 * missing one crashes the app the moment Android tries to start it (build 6
 * shipped without AssistSessionService and would not open).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManifestClassesTest {
    @Test
    fun everyDeclaredComponentExists() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES,
        )
        val names = (info.activities.orEmpty().map { it.name } + info.services.orEmpty().map { it.name })
        assertTrue("manifest lists no services? $names", names.any { it.endsWith("AssistSessionService") })
        val missing = names.filter { runCatching { Class.forName(it) }.isFailure }
        assertTrue("declared in the manifest but missing from the code: $missing", missing.isEmpty())
    }

    @Test
    fun sessionServiceMakesSessions() {
        val service = org.robolectric.Robolectric.buildService(AssistSessionService::class.java).create().get()
        assertTrue(service.onNewSession(null) is AssistSession)
    }
}
