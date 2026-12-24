package com.circlelens.app

import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.circlelens.app.service.CircleLensVoiceInteractionService
import com.circlelens.app.update.AppUpdater
import com.circlelens.app.update.UpdateInfo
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
            setPadding(px(24), px(48), px(24), px(32))
        }

        // Top row: Gemini gradient accent bar on left + Settings icon on right
        val topRow = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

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
        topRow.addView(
            accentBar,
            FrameLayout.LayoutParams(px(64), px(5), Gravity.START or Gravity.CENTER_VERTICAL)
        )

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            textSize = 22f
            setTextColor(Color.parseColor("#D0D7E2"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1C2028"))
                cornerRadius = 20f * dp
            }
            setOnClickListener { showSettingsMenu(it) }
        }
        topRow.addView(
            settingsBtn,
            FrameLayout.LayoutParams(px(40), px(40), Gravity.END or Gravity.CENTER_VERTICAL)
        )

        root.addView(topRow)

        val title = TextView(this).apply {
            text = getString(R.string.setup_title)
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, px(12), 0, px(6))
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

        // Privacy + version footer
        val footer = TextView(this).apply {
            val ver = AppUpdater.getCurrentVersionName(this@MainActivity)
            text = "CircleLens v$ver · RAM-only screenshots · Zero Gallery clutter"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6E7684"))
            setPadding(0, px(16), 0, 0)
        }
        root.addView(footer)

        scroll.addView(root)
        setContentView(scroll)

        // Automatically check for a newer release when opening the app
        AppUpdater.checkForUpdate(
            activity = this,
            onUpdateAvailable = { info -> showUpdateDialog(info) }
        )
    }

    private fun showSettingsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Check for updates")
        popup.menu.add(0, 2, 1, "About")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show()
                    AppUpdater.checkForUpdate(
                        activity = this,
                        onUpdateAvailable = { info -> showUpdateDialog(info) },
                        onUpToDate = {
                            Toast.makeText(
                                this,
                                "You're on the latest version (v${AppUpdater.getCurrentVersionName(this)}).",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onError = { err ->
                            Toast.makeText(this, "Update check failed: $err", Toast.LENGTH_SHORT).show()
                        }
                    )
                    true
                }

                2 -> {
                    showAboutDialog()
                    true
                }

                else -> false
            }
        }
        popup.show()
    }

    private fun showAboutDialog() {
        val ver = AppUpdater.getCurrentVersionName(this)
        AlertDialog.Builder(this)
            .setTitle("About CircleLens")
            .setMessage(
                "Version: v$ver\n\n" +
                    "Instant Circle-to-Search for Android 13+ powered by Android's Digital Assistant API.\n\n" +
                    "• Screenshots stay strictly in RAM\n" +
                    "• Slide-down Google Lens bottom sheet\n" +
                    "• Zero Gallery clutter"
            )
            .setPositiveButton("OK", null)
            .setNeutralButton("GitHub") { _, _ ->
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/mrduhlol/CircleLens"))
                )
            }
            .show()
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Update Available (v${info.versionName})")
            .setMessage("A new version of CircleLens is ready.\n\n${info.notes}")
            .setNegativeButton("Later", null)
            .setPositiveButton("Update", null)
            .create()

        dialog.setOnShowListener {
            val updateBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            updateBtn.setOnClickListener {
                updateBtn.isEnabled = false
                updateBtn.text = "Downloading…"
                AppUpdater.downloadAndInstall(
                    activity = this,
                    info = info,
                    onProgress = { pct ->
                        updateBtn.text = "Downloading $pct%"
                    },
                    onError = { err ->
                        updateBtn.isEnabled = true
                        updateBtn.text = "Update"
                        Toast.makeText(this, "Update failed: $err", Toast.LENGTH_LONG).show()
                    }
                )
            }
        }
        dialog.show()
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
