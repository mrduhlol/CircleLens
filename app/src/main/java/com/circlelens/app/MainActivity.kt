package com.circlelens.app

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.circlelens.app.service.CircleLensVoiceInteractionService
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        val pad = (24 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(this).apply {
            text = getString(R.string.setup_title)
            textSize = 28f
        }

        val subtitle = TextView(this).apply {
            text = getString(R.string.setup_subtitle)
            textSize = 15f
            setPadding(0, (8 * dp).toInt(), 0, (24 * dp).toInt())
        }

        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, (24 * dp).toInt())
        }

        val btnAssistant = MaterialButton(this).apply {
            text = getString(R.string.btn_set_assistant)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            }
        }

        val btnPower = MaterialButton(this).apply {
            text = getString(R.string.btn_power_gesture)
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                    // Ignore if settings unavailable
                }
            }
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(statusView)
        root.addView(btnAssistant)
        root.addView(btnPower)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val isActive = VoiceInteractionService.isActiveService(
            this,
            ComponentName(this, CircleLensVoiceInteractionService::class.java)
        )
        statusView.text = getString(
            if (isActive) R.string.status_ready else R.string.status_not_set
        )
    }
}
