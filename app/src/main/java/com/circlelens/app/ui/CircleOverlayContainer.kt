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
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.circlelens.app.R
import kotlin.math.max

/**
 * Restrained, hardware-accelerated overlay container:
 * 1. Quiet GPU CircleOverlayView (subtle scrim, fluid stroke, spotlight cutout)
 * 2. Minimal dark-glass bottom pill with crisp vector icons and calm 180ms transition
 * 3. Accessible top-right close button + Escape key dismissal + WindowInsets support
 */
class CircleOverlayContainer(
    context: Context,
    onCropReady: (Bitmap) -> Unit,
    private val onDismiss: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val overlayView: CircleOverlayView
    private val bottomDock: LinearLayout
    private val closeButton: ImageButton

    init {
        isFocusableInTouchMode = true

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

        // Quiet top-right circular close button with crisp vector icon
        val closeBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC16181D"))
            setStroke(px(1), Color.parseColor("#24FFFFFF"))
        }
        closeButton = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(10), px(10), px(10), px(10))
            elevation = 6f * density
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
                closeBg,
                null
            )
            contentDescription = "Close overlay"
            setOnClickListener { onDismiss() }
        }
        addView(
            closeButton,
            LayoutParams(px(40), px(40), Gravity.TOP or Gravity.END).apply {
                topMargin = px(44)
                marginEnd = px(18)
            }
        )

        // Minimal, unobtrusive bottom pill dock
        val dockBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f * density
            setColor(Color.parseColor("#E016181D"))
            setStroke(px(1), Color.parseColor("#22FFFFFF"))
        }
        bottomDock = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = dockBg
            elevation = 6f * density
            setPadding(px(16), px(6), px(6), px(6))
        }

        val hintLabel = TextView(context).apply {
            text = context.getString(R.string.hint_circle)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#E8EAED"))
            setPadding(0, 0, px(14), 0)
        }
        bottomDock.addView(hintLabel)

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#24FFFFFF"))
        }
        bottomDock.addView(
            divider,
            LinearLayout.LayoutParams(px(1), px(18)).apply {
                marginEnd = px(6)
            }
        )

        val fullBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(Color.parseColor("#1EFFFFFF"))
        }
        val fullScreenBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(7), px(12), px(7))
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
                fullBtnBg,
                null
            )
            contentDescription = context.getString(R.string.action_full_screen)
            setOnClickListener {
                hideDock()
                overlayView.submitFullScreen()
            }
        }
        val fullIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_fullscreen)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#D2E3FC"))
        }
        fullScreenBtn.addView(
            fullIcon,
            LinearLayout.LayoutParams(px(15), px(15)).apply {
                marginEnd = px(6)
            }
        )
        val fullLabel = TextView(context).apply {
            text = context.getString(R.string.action_full_screen)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#D2E3FC"))
        }
        fullScreenBtn.addView(fullLabel)
        bottomDock.addView(fullScreenBtn)

        addView(
            bottomDock,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = px(28)
            }
        )

        // Respect system bars & display cutouts on all DPIs
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            (closeButton.layoutParams as LayoutParams).apply {
                topMargin = max(bars.top, px(24)) + px(12)
                marginEnd = bars.right + px(18)
            }
            (bottomDock.layoutParams as LayoutParams).apply {
                bottomMargin = max(bars.bottom, px(16)) + px(18)
            }
            requestLayout()
            insets
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP) {
            onDismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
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
            bottomDock.translationY = 16f * density
            bottomDock.visibility = View.VISIBLE
            bottomDock.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator())
                .start()

            closeButton.alpha = 0f
            closeButton.animate()
                .alpha(1f)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            bottomDock.alpha = 1f
            bottomDock.translationY = 0f
            bottomDock.visibility = View.VISIBLE
            closeButton.alpha = 1f
        }
    }

    private fun hideDock() {
        bottomDock.animate().cancel()
        bottomDock.animate()
            .alpha(0f)
            .translationY(10f * density)
            .setDuration(110L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { bottomDock.visibility = View.INVISIBLE }
            .start()
    }

    private fun px(dp: Int): Int = (dp * density).toInt()
}
