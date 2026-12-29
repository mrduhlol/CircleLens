package com.circlelens.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.circlelens.app.lens.LensLauncher
import com.circlelens.app.service.CircleLensVoiceInteractionService
import com.circlelens.app.update.AppUpdater
import com.circlelens.app.update.UpdateInfo
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private lateinit var statusPill: TextView
    private lateinit var lensWarningPill: TextView
    private lateinit var testOverlayBtn: MaterialButton
    private var dp = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        dp = resources.displayMetrics.density

        AppUpdater.clearStaleUpdates(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#111318"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(48), px(24), px(32))
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                px(24) + bars.left,
                px(20) + bars.top,
                px(24) + bars.right,
                px(24) + bars.bottom
            )
            insets
        }

        // Top row: App title on left + clean vector Settings button on right
        val topRow = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val title = TextView(this).apply {
            text = getString(R.string.setup_title)
            textSize = 28f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        topRow.addView(
            title,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        )

        val settingsBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(10), px(10), px(10), px(10))
            contentDescription = "Settings"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1C2028"))
            }
            setOnClickListener { showSettingsMenu(it) }
        }
        topRow.addView(
            settingsBtn,
            FrameLayout.LayoutParams(px(40), px(40), Gravity.END or Gravity.CENTER_VERTICAL)
        )

        root.addView(topRow)

        val subtitle = TextView(this).apply {
            text = getString(R.string.setup_subtitle)
            textSize = 14.5f
            setTextColor(Color.parseColor("#A8B0BC"))
            setLineSpacing(4f * dp, 1f)
            setPadding(0, px(8), 0, px(20))
        }
        root.addView(subtitle)

        // Status pill
        statusPill = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(8), px(14), px(8))
        }
        root.addView(
            statusPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(12)
            }
        )

        // Optional warning pill if Google Lens / Google App isn't installed
        lensWarningPill = TextView(this).apply {
            text = getString(R.string.status_no_lens)
            textSize = 12f
            setTextColor(Color.parseColor("#F28B82"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B1F21"))
                cornerRadius = 16f * dp
            }
            setPadding(px(14), px(8), px(14), px(8))
            visibility = View.GONE
        }
        root.addView(
            lensWarningPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(16)
            }
        )

        // Test Overlay button (visible when CircleLens is active)
        testOverlayBtn = MaterialButton(this).apply {
            text = getString(R.string.btn_test_overlay)
            cornerRadius = px(12)
            visibility = View.GONE
            setOnClickListener {
                if (!CircleLensVoiceInteractionService.triggerSession()) {
                    Toast.makeText(
                        this@MainActivity,
                        "Long-press power button once to wake the assistant service.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        root.addView(
            testOverlayBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(20)
            }
        )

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
                heading = "Map Power Button (or Quick Settings)",
                body = "Go to System → Gestures → Press & hold power button and choose Digital assistant, or add the CircleLens Quick Settings tile.",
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

        // Check for a newer release once per fresh launch (skip on screen rotation)
        if (savedInstanceState == null) {
            AppUpdater.checkForUpdate(
                activity = this,
                onUpdateAvailable = { info -> showUpdateDialog(info) }
            )
        }
    }

    private fun showSettingsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "App icon")
        popup.menu.add(0, 2, 1, "Search target")
        popup.menu.add(0, 3, 2, "Check for updates")
        popup.menu.add(0, 4, 3, "About")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    showIconPickerDialog()
                    true
                }

                2 -> {
                    showTargetPickerDialog()
                    true
                }

                3 -> {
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

                4 -> {
                    showAboutDialog()
                    true
                }

                else -> false
            }
        }
        popup.show()
    }

    private fun showIconPickerDialog() {
        val sapphireAlias = ComponentName(this, "$packageName.LauncherSapphire")
        val emeraldAlias = ComponentName(this, "$packageName.LauncherEmerald")
        val isEmeraldActive = packageManager.getComponentEnabledSetting(emeraldAlias) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        val options = arrayOf(
            "Sapphire / Amber Iris",
            "Emerald / Molten Gold Iris"
        )
        AlertDialog.Builder(this)
            .setTitle("App Icon")
            .setSingleChoiceItems(options, if (isEmeraldActive) 1 else 0) { dialog, which ->
                val enableEmerald = (which == 1)
                packageManager.setComponentEnabledSetting(
                    sapphireAlias,
                    if (enableEmerald) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                packageManager.setComponentEnabledSetting(
                    emeraldAlias,
                    if (enableEmerald) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
                Toast.makeText(
                    this,
                    "App icon updated — your launcher will refresh shortly.",
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTargetPickerDialog() {
        val options = arrayOf(
            "Google Lens (instant handoff)",
            "System Share Sheet (choose any app)"
        )
        val current = if (LensLauncher.getTargetMode(this) == LensLauncher.TARGET_SHARE_SHEET) 1 else 0
        AlertDialog.Builder(this)
            .setTitle("Search Target")
            .setSingleChoiceItems(options, current) { dialog, which ->
                val mode = if (which == 1) {
                    LensLauncher.TARGET_SHARE_SHEET
                } else {
                    LensLauncher.TARGET_GOOGLE_LENS
                }
                LensLauncher.setTargetMode(this, mode)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAboutDialog() {
        val ver = AppUpdater.getCurrentVersionName(this)
        AlertDialog.Builder(this)
            .setTitle("About CircleLens")
            .setMessage(
                "Version: v$ver\n\n" +
                    "Instant Circle-to-Search for Android 13+ powered by Android's Digital Assistant API.\n\n" +
                    "• Screenshots stay strictly in RAM\n" +
                    "• Instant native Google Lens handoff\n" +
                    "• Quick Settings tile & full-screen action\n" +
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
                    onPermissionRequired = {
                        updateBtn.isEnabled = true
                        updateBtn.text = "Update"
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
            statusPill.text = getString(R.string.status_active)
            statusPill.setTextColor(Color.parseColor("#81C995"))
            statusPill.background = GradientDrawable().apply {
                setColor(Color.parseColor("#183324"))
                cornerRadius = 20f * dp
            }
            testOverlayBtn.visibility = View.VISIBLE
        } else {
            statusPill.text = getString(R.string.status_setup_needed)
            statusPill.setTextColor(Color.parseColor("#FDD663"))
            statusPill.background = GradientDrawable().apply {
                setColor(Color.parseColor("#332B14"))
                cornerRadius = 20f * dp
            }
            testOverlayBtn.visibility = View.GONE
        }

        lensWarningPill.visibility =
            if (LensLauncher.isGoogleLensAvailable(this)) View.GONE else View.VISIBLE
    }

    private fun px(value: Int): Int = (value * dp).toInt()
}
