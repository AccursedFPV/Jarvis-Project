package com.jarvisproject.app

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistServiceTest {
    @Test
    fun serviceStartsAndStopsCleanly() {
        val controller = Robolectric.buildService(AssistService::class.java).create()
        val service = controller.get()
        service.onReady()
        service.onShutdown()
        controller.destroy()
    }

    @Test
    fun recognizerProxyStarts() {
        Robolectric.buildService(ProxyRecognitionService::class.java).create().destroy()
    }
}
