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
import android.view.MotionEvent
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
import com.circlelens.app.service.PreviewOwnership
import kotlin.math.max

/**
 * Restrained, hardware-accelerated overlay container:
 * 1. Quiet GPU CircleOverlayView (subtle scrim, fluid stroke, spotlight cutout)
 * 2. Minimal dark-glass bottom pill with crisp vector icons and calm 180ms transition
 * 3. Accessible top-right close button + Escape key dismissal + WindowInsets support
 */
class CircleOverlayContainer(
    context: Context,
    onSelectionReady: (SelectionRequest) -> Unit,
    private val onDismiss: () -> Unit,
    onSelectionInvalidated: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val overlayView: CircleOverlayView
    private val bottomDock: LinearLayout
    private val closeButton: ImageButton
    private val previewSheet: LinearLayout
    private val previewImage: ImageView
    private val openInLensBtn: TextView
    private val recircleBtn: TextView

    private val previewOwnership = PreviewOwnership<Bitmap>()
    private var sheetDragStartRawY = 0f
    private var sheetDragging = false
    private var sheetDragStartTranslationY = 0f
    private val sheetCancellation = PreviewSheetCancellation(onSelectionInvalidated)
    private var onOpenInLensAction: ((Bitmap) -> Unit)? = null

    init {
        isFocusableInTouchMode = true

        overlayView = CircleOverlayView(
            context = context,
            onSelectionReady = onSelectionReady,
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
            LayoutParams(px(48), px(48), Gravity.TOP or Gravity.END).apply {
                topMargin = px(44)
                marginEnd = px(14)
            }
        )

        // Dark-teal frosted glass bottom pill matching the starter bloom
        val dockBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f * density
            setColor(Color.parseColor("#E60D1716"))
            setStroke(px(1), Color.parseColor("#382DD4BF"))
        }
        bottomDock = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = dockBg
            elevation = 8f * density
            setPadding(px(14), px(6), px(6), px(6))
        }

        // Subtle glowing teal status dot
        val statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2DD4BF"))
            }
        }
        bottomDock.addView(
            statusDot,
            LinearLayout.LayoutParams(px(7), px(7)).apply {
                marginEnd = px(10)
            }
        )

        val hintLabel = TextView(context).apply {
            text = context.getString(R.string.hint_circle)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#F3F4F6"))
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
            setColor(Color.parseColor("#222DD4BF"))
        }
        val fullScreenBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(7), px(12), px(7))
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#442DD4BF")),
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
            imageTintList = ColorStateList.valueOf(Color.parseColor("#5EEAD4"))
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
            setTextColor(Color.parseColor("#99F6E4"))
        }
        fullScreenBtn.addView(fullLabel)
        bottomDock.addView(fullScreenBtn)

        addView(
            bottomDock,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = px(28)
            }
        )

        // True floating bottom window (rounded all 4 corners, floats above nav bar, compact layout)
        val sheetBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 26f * density
            setColor(Color.parseColor("#EB11141B"))
            setStroke(px(1), Color.parseColor("#26FFFFFF"))
        }
        previewSheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetBg
            elevation = 16f * density
            visibility = View.GONE
            setPadding(px(16), px(10), px(16), px(16))
        }

        // Centered drag handle pill
        val dragHandle = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 2f * density
                setColor(Color.parseColor("#4DFFFFFF"))
            }
        }
        previewSheet.addView(
            dragHandle,
            LinearLayout.LayoutParams(px(34), px(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = px(12)
            }
        )

        // Compact horizontal body: rounded crop thumbnail on left + controls on right
        val bodyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        previewImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1C2028"))
                cornerRadius = 14f * density
            }
            clipToOutline = true
            setPadding(px(2), px(2), px(2), px(2))
            contentDescription = "Cropped selection preview"
        }
        bodyRow.addView(
            previewImage,
            LinearLayout.LayoutParams(px(80), px(80)).apply {
                marginEnd = px(14)
            }
        )

        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val previewLabel = TextView(context).apply {
            text = "Local crop preview · Swipe down to close"
            textSize = 11.5f
            setTextColor(Color.parseColor("#9AA0A6"))
            setPadding(0, 0, 0, px(10))
        }
        rightCol.addView(previewLabel)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val lensBtnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(Color.parseColor("#2DD4BF"))
        }
        openInLensBtn = TextView(context).apply {
            text = "Open in Lens"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#0B1314"))
            gravity = Gravity.CENTER
            setPadding(px(16), px(9), px(16), px(9))
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33000000")),
                lensBtnBg,
                null
            )
            setOnClickListener {
                val action = onOpenInLensAction ?: return@setOnClickListener
                val owned = previewOwnership.take() ?: return@setOnClickListener
                // Transfer the bitmap out of UI ownership before queuing background export.
                // A swipe/recircle can now clear the sheet without recycling an in-flight bitmap.
                previewImage.setImageDrawable(null)
                onOpenInLensAction = null
                isEnabled = false
                text = "Opening Lens…"
                action(owned)
            }
        }
        actionsRow.addView(
            openInLensBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = px(8)
            }
        )

        val recircleBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(Color.parseColor("#1AFFFFFF"))
        }
        recircleBtn = TextView(context).apply {
            text = "Recircle"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(px(14), px(9), px(14), px(9))
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
                recircleBg,
                null
            )
            setOnClickListener {
                sheetCancellation.recircle {
                    hidePreviewSheet()
                    overlayView.resetSelectionForRecircle()
                    showDock(animated = true)
                }
            }
        }
        actionsRow.addView(recircleBtn)
        rightCol.addView(actionsRow)
        bodyRow.addView(rightCol)
        previewSheet.addView(bodyRow)

        // Finger-following vertical swipe-down dismissal on the sheet
        previewSheet.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    sheetDragStartRawY = event.rawY
                    sheetDragStartTranslationY = v.translationY
                    sheetDragging = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (sheetDragging) {
                        val dy = event.rawY - sheetDragStartRawY
                        v.translationY = (sheetDragStartTranslationY + dy).coerceAtLeast(0f)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (sheetDragging) {
                        sheetDragging = false
                        val dismiss = sheetCancellation.finishSwipe(
                            released = event.actionMasked == MotionEvent.ACTION_UP,
                            dragDyPx = event.rawY - sheetDragStartRawY,
                            sheetHeightPx = v.height.toFloat(),
                            minDismissPx = 68f * density
                        )
                        if (dismiss) {
                            v.animate()
                                .translationY(v.height.toFloat() + px(32))
                                .alpha(0f)
                                .setDuration(140L)
                                .setInterpolator(DecelerateInterpolator())
                                .withEndAction {
                                    hidePreviewSheet()
                                    onDismiss()
                                }
                                .start()
                        } else {
                            v.animate()
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(150L)
                                .setInterpolator(DecelerateInterpolator())
                                .start()
                        }
                    }
                    true
                }

                else -> false
            }
        }

        addView(
            previewSheet,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = px(12)
                marginEnd = px(12)
                bottomMargin = px(20)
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
            (previewSheet.layoutParams as LayoutParams).apply {
                marginStart = bars.left + px(12)
                marginEnd = bars.right + px(12)
                bottomMargin = max(bars.bottom, px(12)) + px(14)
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

    fun setAssistCandidates(candidates: List<TapObjectDetector.Candidate>) {
        overlayView.setAssistCandidates(candidates)
    }

    fun setAssistStructure(structure: AssistStructure?) {
        overlayView.setAssistStructure(structure)
    }

    fun showPreviewSheet(
        cropped: Bitmap,
        onOpenInLens: (Bitmap) -> Unit
    ) {
        recyclePreviewBitmap()
        previewOwnership.replace(cropped) { if (!it.isRecycled) it.recycle() }
        openInLensBtn.isEnabled = true
        openInLensBtn.text = "Open in Lens"
        onOpenInLensAction = onOpenInLens
        previewImage.setImageBitmap(cropped)

        hideDock()
        previewSheet.animate().cancel()
        previewSheet.visibility = View.VISIBLE
        previewSheet.alpha = 0f
        previewSheet.translationY = 120f * density
        previewSheet.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun hidePreviewSheet() {
        previewSheet.animate().cancel()
        sheetDragging = false
        previewSheet.visibility = View.GONE
        previewSheet.translationY = 0f
        previewSheet.alpha = 1f
        onOpenInLensAction = null
        recyclePreviewBitmap()
    }

    private fun recyclePreviewBitmap() {
        previewImage.setImageDrawable(null)
        previewOwnership.discard { if (!it.isRecycled) it.recycle() }
    }

    fun animateDismiss(onComplete: () -> Unit) {
        animate().cancel()
        previewSheet.animate().cancel()
        bottomDock.animate().cancel()
        closeButton.animate().cancel()

        if (previewSheet.visibility == View.VISIBLE) {
            previewSheet.animate()
                .translationY(previewSheet.height.toFloat() + px(32))
                .alpha(0f)
                .setDuration(120L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        animate()
            .alpha(0f)
            .setDuration(120L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                alpha = 1f
                onComplete()
            }
            .start()
    }

    fun clear() {
        animate().cancel()
        alpha = 1f
        bottomDock.animate().cancel()
        closeButton.animate().cancel()
        hidePreviewSheet()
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

            if (closeButton.visibility != View.VISIBLE || closeButton.alpha < 0.99f) {
                closeButton.alpha = 0f
                closeButton.visibility = View.VISIBLE
                closeButton.animate()
                    .alpha(1f)
                    .setDuration(160L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        } else {
            bottomDock.alpha = 1f
            bottomDock.translationY = 0f
            bottomDock.visibility = View.VISIBLE
            closeButton.alpha = 1f
            closeButton.visibility = View.VISIBLE
        }
    }

    private fun hideDock() {
        bottomDock.animate().cancel()
        closeButton.animate().cancel()
        bottomDock.animate()
            .alpha(0f)
            .translationY(10f * density)
            .setDuration(110L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { bottomDock.visibility = View.INVISIBLE }
            .start()
        closeButton.animate()
            .alpha(0f)
            .setDuration(110L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { closeButton.visibility = View.INVISIBLE }
            .start()
    }

    private fun px(dp: Int): Int = (dp * density).toInt()

    companion object {
        /**
         * Pure JVM-testable swipe-down dismiss threshold for the in-place preview sheet.
         */
        internal fun shouldDismissSheet(
            dragDyPx: Float,
            sheetHeightPx: Float,
            minDismissPx: Float
        ): Boolean {
            return PreviewSheetCancellation.shouldDismiss(dragDyPx, sheetHeightPx, minDismissPx)
        }
    }
}
