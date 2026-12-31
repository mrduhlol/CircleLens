package com.circlelens.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import com.circlelens.app.MainActivity

/**
 * Quick Settings Tile that triggers CircleLens without needing the power-button gesture.
 */
class CircleLensTileService : TileService() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onStartListening() {
        super.onStartListening()
        val isActive = VoiceInteractionService.isActiveService(
            this,
            ComponentName(this, CircleLensVoiceInteractionService::class.java)
        )
        qsTile?.apply {
            state = if (isActive) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val isActive = VoiceInteractionService.isActiveService(
            this,
            ComponentName(this, CircleLensVoiceInteractionService::class.java)
        )
        if (!isActive) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }

        // Brief delay allows the Quick Settings shade to collapse before capturing the screen
        handler.postDelayed({
            CircleLensVoiceInteractionService.triggerSession()
        }, 350L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
