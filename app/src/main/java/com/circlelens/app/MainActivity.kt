package com.circlelens.app

import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.circlelens.app.service.CircleLensVoiceInteractionService
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private lateinit var statusPill: TextView
    private var dp = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#111318"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(56), px(24), px(32))
        }

        // Gradient accent bar
        val accentBar = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#4285F4"),
                    Color.parseColor("#9B72CB"),
                    Color.parseColor("#D96570"),
                    Color.parseColor("#F4B400"),
                    Color.parseColor("#34A853")
                )
            ).apply {
                cornerRadius = 4f * dp
            }
        }
        root.addView(accentBar, LinearLayout.LayoutParams(px(64), px(5)))

        val title = TextView(this).apply {
            text = getString(R.string.setup_title)
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, px(16), 0, px(6))
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = getString(R.string.setup_subtitle)
            textSize = 15f
            setTextColor(Color.parseColor("#A8B0BC"))
            setLineSpacing(4f * dp, 1f)
            setPadding(0, 0, 0, px(20))
        }
        root.addView(subtitle)

        // Status pill
        statusPill = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(8), px(14), px(8))
        }
        val pillParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = px(28)
        }
        root.addView(statusPill, pillParams)

        // Step 1 Card
        root.addView(
            buildStepCard(
                stepLabel = "STEP 1",
                heading = "Set as Digital Assistant",
                body = "Allows instant RAM-only screen capture with zero Gallery saves and ~150ms launch.",
                buttonText = getString(R.string.btn_set_assistant)
            ) {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            }
        )

        // Step 2 Card
        root.addView(
            buildStepCard(
                stepLabel = "STEP 2",
                heading = "Map Power Button",
                body = "Go to System → Gestures → Press & hold power button and choose Digital assistant.",
                buttonText = getString(R.string.btn_power_gesture)
            ) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                    // Ignore if unavailable
                }
            }
        )

        // Privacy footer
        val footer = TextView(this).apply {
            text = "RAM-only screenshots · Private cache · Zero Gallery clutter"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6E7684"))
            setPadding(0, px(16), 0, 0)
        }
        root.addView(footer)

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun buildStepCard(
        stepLabel: String,
        heading: String,
        body: String,
        buttonText: String,
        onClick: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1C2028"))
                cornerRadius = 20f * dp
            }
            setPadding(px(20), px(18), px(20), px(18))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(16)
            }
        }

        val step = TextView(this).apply {
            text = stepLabel
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#8AB4F8"))
            letterSpacing = 0.08f
        }

        val title = TextView(this).apply {
            text = heading
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, px(4), 0, px(6))
        }

        val desc = TextView(this).apply {
            text = body
            textSize = 14f
            setTextColor(Color.parseColor("#A8B0BC"))
            setLineSpacing(3f * dp, 1f)
            setPadding(0, 0, 0, px(14))
        }

        val btn = MaterialButton(this).apply {
            text = buttonText
            cornerRadius = px(12)
            setOnClickListener { onClick() }
        }

        card.addView(step)
        card.addView(title)
        card.addView(desc)
        card.addView(btn)
        return card
    }

    override fun onResume() {
        super.onResume()
        val isActive = VoiceInteractionService.isActiveService(
            this,
            ComponentName(this, CircleLensVoiceInteractionService::class.java)
        )
        if (isActive) {
            statusPill.text = "●  Active — long-press power to circle"
            statusPill.setTextColor(Color.parseColor("#81C995"))
            statusPill.background = GradientDrawable().apply {
                setColor(Color.parseColor("#183324"))
                cornerRadius = 20f * dp
            }
        } else {
            statusPill.text = "●  Setup needed — select CircleLens as Assistant"
            statusPill.setTextColor(Color.parseColor("#FDD663"))
            statusPill.background = GradientDrawable().apply {
                setColor(Color.parseColor("#332B14"))
                cornerRadius = 20f * dp
            }
        }
    }

    private fun px(value: Int): Int = (value * dp).toInt()
}
