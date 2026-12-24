package com.circlelens.app.service

import android.content.Intent
import android.speech.RecognitionService

/**
 * Minimal stub required by Android's VoiceInteractionService validator.
 */
class CircleLensRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) = Unit
    override fun onCancel(listener: Callback?) = Unit
    override fun onStopListening(listener: Callback?) = Unit
}
