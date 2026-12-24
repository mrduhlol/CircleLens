package com.circlelens.app.service

import android.service.voice.VoiceInteractionService

/**
 * Persistent Digital Assistant service kept warm by Android 13+
 * so long-pressing the power button opens CircleLens in ~150–200ms.
 */
class CircleLensVoiceInteractionService : VoiceInteractionService()
