package com.circlelens.app.ui

import android.app.assist.AssistStructure
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.circlelens.app.R
import kotlin.math.max

/**
 * Hardware-accelerated FrameLayout hosting:
 * 1. GPU-only CircleOverlayView (AGSL Gemini aura + spotlight cutout + stroke)
 * 2. Real Material 3 floating dark-glass bottom pill dock with spring entrance & touch ripples
 * 3. Real floating top-right close button respecting WindowInsets
 */
class CircleOverlayContainer(
    context: Context,
    onCropReady: (Bitmap) -> Unit,
    onDismiss: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val overlayView: CircleOverlayView
    private val bottomDock: LinearLayout
    private val closeButton: TextView

    init {
        overlayView = CircleOverlayView(
            context = context,
            onCropReady = onCropReady,
            onDismiss = onDismiss,
            onDrawingStarted = { hideDock() },
            onDrawingCancelled = { showDock(animated = true) }
        )
        addView(
            overlayView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        // Floating top-right close button (real View with elevation + ripple)
        val closeBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC181B22"))
            setStroke(px(1), Color.parseColor("#2EFFFFFF"))
        }
        closeButton = TextView(context).apply {
            text = "✕"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            elevation = 8f * density
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#44FFFFFF")),
                closeBg,
                null
            )
            contentDescription = "Close"
            setOnClickListener { onDismiss() }
        }
        addView(
            closeButton,
            LayoutParams(px(40), px(40), Gravity.TOP or Gravity.END).apply {
                topMargin = px(44)
                marginEnd = px(18)
            }
        )

        // Floating Material 3 dark-glass bottom pill dock
        val dockBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28f * density
            setColor(Color.parseColor("#EB181B22"))
            setStroke(px(1), Color.parseColor("#2EFFFFFF"))
        }
        bottomDock = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = dockBg
            elevation = 14f * density
            setPadding(px(16), px(8), px(8), px(8))
        }

        val sparkleIcon = TextView(context).apply {
            text = "✦"
            textSize = 16f
            setTextColor(Color.parseColor("#8AB4F8"))
            setPadding(0, 0, px(10), 0)
        }
        bottomDock.addView(sparkleIcon)

        val hintLabel = TextView(context).apply {
            text = context.getString(R.string.hint_circle)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#F1F3F4"))
            setPadding(0, 0, px(14), 0)
        }
        bottomDock.addView(hintLabel)

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#29FFFFFF"))
        }
        bottomDock.addView(
            divider,
            LinearLayout.LayoutParams(px(1), px(20)).apply {
                marginEnd = px(6)
            }
        )

        val fullBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(Color.parseColor("#268AB4F8"))
        }
        val fullScreenBtn = TextView(context).apply {
            text = context.getString(R.string.action_full_screen)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#A8C7FA"))
            gravity = Gravity.CENTER
            setPadding(px(14), px(8), px(14), px(8))
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#448AB4F8")),
                fullBtnBg,
                null
            )
            setOnClickListener {
                hideDock()
                overlayView.submitFullScreen()
            }
        }
        bottomDock.addView(fullScreenBtn)

        addView(
            bottomDock,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = px(32)
            }
        )

        // Apply real WindowInsets so controls never overlap status bars, cutouts, or nav bars
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            (closeButton.layoutParams as LayoutParams).apply {
                topMargin = max(bars.top, px(24)) + px(12)
                marginEnd = bars.right + px(18)
            }
            (bottomDock.layoutParams as LayoutParams).apply {
                bottomMargin = max(bars.bottom, px(16)) + px(20)
            }
            requestLayout()
            insets
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        overlayView.setScreenshot(bitmap)
        showDock(animated = true)
    }

    fun setAssistStructure(structure: AssistStructure?) {
        overlayView.setAssistStructure(structure)
    }

    fun clear() {
        bottomDock.animate().cancel()
        closeButton.animate().cancel()
        overlayView.clear()
    }

    private fun showDock(animated: Boolean) {
        bottomDock.animate().cancel()
        closeButton.animate().cancel()
        if (animated) {
            bottomDock.alpha = 0f
            bottomDock.translationY = 28f * density
            bottomDock.visibility = View.VISIBLE
            bottomDock.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(OvershootInterpolator(1.2f))
                .start()

            closeButton.alpha = 0f
            closeButton.scaleX = 0.85f
            closeButton.scaleY = 0.85f
            closeButton.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            bottomDock.alpha = 1f
            bottomDock.translationY = 0f
            bottomDock.visibility = View.VISIBLE
            closeButton.alpha = 1f
            closeButton.scaleX = 1f
            closeButton.scaleY = 1f
        }
    }

    private fun hideDock() {
        bottomDock.animate().cancel()
        bottomDock.animate()
            .alpha(0f)
            .translationY(16f * density)
            .setDuration(120L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { bottomDock.visibility = View.INVISIBLE }
            .start()
    }

    private fun px(dp: Int): Int = (dp * density).toInt()
}
