package com.circlelens.app.service

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import java.lang.ref.WeakReference

/**
 * Persistent Digital Assistant service kept warm by Android 13+
 * so long-pressing the power button opens CircleLens in ~150–200ms.
 */
class CircleLensVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        activeInstance = WeakReference(this)
    }

    override fun onShutdown() {
        activeInstance = null
        super.onShutdown()
    }

    companion object {
        @Volatile
        private var activeInstance: WeakReference<CircleLensVoiceInteractionService>? = null

        fun triggerSession(): Boolean {
            val service = activeInstance?.get() ?: return false
            return try {
                service.showSession(
                    Bundle(),
                    VoiceInteractionSession.SHOW_WITH_SCREENSHOT
                )
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
