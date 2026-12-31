package com.circlelens.app.ui

import android.animation.ValueAnimator
import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight crop request passed off the UI thread to CircleLensSession's ioExecutor.
 * Zero full-screen HARDWARE bitmap copies ever happen on the main thread.
 */
data class SelectionRequest(
    val screenshot: Bitmap,
    val viewWidth: Int,
    val viewHeight: Int,
    val rect: RectF?,          // non-null for circle / full-screen / AssistStructure tap hit
    val tapX: Float = 0f,      // used only when rect == null (bitmap border-scan fallback)
    val tapY: Float = 0f
)

/**
 * Clean, 120Hz hardware-accelerated "Obsidian & Molten Amber" Circle-to-Search canvas:
 * - Zero LAYER_TYPE_SOFTWARE, zero per-frame dot loops, zero UI-thread Bitmap.copy
 * - Quiet obsidian scrim + 3-layer molten amber-to-white incandescent laser stroke
 * - Touch-slop guard before hiding dock; ACTION_CANCEL resets instead of dismissing
 * - Precomputed spotlightClipPath & bracketPath + smooth stroke fade-out on selection lock
 */
class CircleOverlayView(
    context: Context,
    private val onSelectionReady: (SelectionRequest) -> Unit,
    private val onDismiss: () -> Unit,
    private val onDrawingStarted: () -> Unit = {},
    private val onDrawingCancelled: () -> Unit = {}
) : View(context) {

    private var screenshot: Bitmap? = null
    private var assistCandidates: List<TapObjectDetector.Candidate> = emptyList()

    private val strokePath = Path()
    private val bracketPath = Path()
    private val spotlightClipPath = Path()

    private var isDrawing = false
    private var hasExceededSlop = false
    private var isFinalized = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var minX = Float.MAX_VALUE
    private var minY = Float.MAX_VALUE
    private var maxX = Float.MIN_VALUE
    private var maxY = Float.MIN_VALUE

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val minSelectionPx = 28f * density
    private val cropPaddingPx = 14f * density
    private val minStrokeStepPx = 2.5f * density

    private var entryAlpha = 0f
    private var spotlightAlpha = 0f

    private var entryAnimator: ValueAnimator? = null
    private var spotlightAnimator: ValueAnimator? = null

    // Ultra-fast 140ms scrim + soft bottom ambient edge (zero RuntimeShader per-pixel cost)
    private val baseScrimPaint = Paint().apply {
        color = Color.argb(28, 4, 8, 12)
        style = Paint.Style.FILL
    }

    private val bottomEdgeGlowPaint = Paint().apply {
        style = Paint.Style.FILL
    }

    // Spotlight dimming outside the selection (50% dark)
    private val spotlightDimPaint = Paint().apply {
        color = Color.argb(128, 4, 8, 10)
        style = Paint.Style.FILL
    }

    // Subtle luminous halo radiating behind the selected rectangle
    private val selectionHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#67E8F9")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Restrained, silky 2-layer luminous white stroke (no clunky thick trail or fingertip blob)
    private val strokeAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(56, 165, 243, 252) // subtle 22% ice-cyan optical aura
        style = Paint.Style.STROKE
        strokeWidth = 6.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val strokeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(248, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3.0f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Crisp 3.5dp pure white rounded L-shaped viewfinder corner brackets
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dstRect = RectF()
    private val selectionRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val glowHeight = 96f * density
            bottomEdgeGlowPaint.shader = LinearGradient(
                0f, h - glowHeight, 0f, h.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb(54, 45, 212, 191)),
                null,
                Shader.TileMode.CLAMP
            )
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        screenshot = bitmap
        resetStroke()
        startEntryAnimation()
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        invalidate()
    }

    fun setAssistCandidates(candidates: List<TapObjectDetector.Candidate>) {
        assistCandidates = candidates
    }

    fun setAssistStructure(structure: AssistStructure?) {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val h = if (height > 0) height else resources.displayMetrics.heightPixels
        assistCandidates = TapObjectDetector.extractCandidates(structure, w, h)
    }

    fun resetSelectionForRecircle() {
        spotlightAnimator?.cancel()
        spotlightAnimator = null
        resetStroke()
        invalidate()
    }

    fun clear() {
        stopAnimations()
        screenshot = null
        assistCandidates = emptyList()
        resetStroke()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stopAnimations()
        super.onDetachedFromWindow()
    }

    private fun startEntryAnimation() {
        stopAnimations()
        entryAlpha = 0f
        spotlightAlpha = 0f

        entryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                entryAlpha = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun startSpotlightAnimation() {
        spotlightAnimator?.cancel()
        spotlightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 100L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                spotlightAlpha = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopAnimations() {
        entryAnimator?.cancel()
        entryAnimator = null
        spotlightAnimator?.cancel()
        spotlightAnimator = null
    }

    private fun resetStroke() {
        strokePath.reset()
        bracketPath.reset()
        spotlightClipPath.reset()
        selectionRect.setEmpty()
        isDrawing = false
        hasExceededSlop = false
        isFinalized = false
        spotlightAlpha = 0f
        activePointerId = MotionEvent.INVALID_POINTER_ID
        minX = Float.MAX_VALUE
        minY = Float.MAX_VALUE
        maxX = Float.MIN_VALUE
        maxY = Float.MIN_VALUE
    }

    private fun precomputeSelectionPaths(rect: RectF) {
        spotlightClipPath.reset()
        spotlightClipPath.addRoundRect(rect, 14f * density, 14f * density, Path.Direction.CW)

        val cornerLen = min(20f * density, min(rect.width(), rect.height()) * 0.32f)
        val r = min(12f * density, cornerLen * 0.6f)
        val l = rect.left
        val t = rect.top
        val ri = rect.right
        val b = rect.bottom

        bracketPath.reset()
        bracketPath.moveTo(l, t + cornerLen)
        bracketPath.lineTo(l, t + r)
        bracketPath.quadTo(l, t, l + r, t)
        bracketPath.lineTo(l + cornerLen, t)

        bracketPath.moveTo(ri - cornerLen, t)
        bracketPath.lineTo(ri - r, t)
        bracketPath.quadTo(ri, t, ri, t + r)
        bracketPath.lineTo(ri, t + cornerLen)

        bracketPath.moveTo(ri, b - cornerLen)
        bracketPath.lineTo(ri, b - r)
        bracketPath.quadTo(ri, b, ri - r, b)
        bracketPath.lineTo(ri - cornerLen, b)

        bracketPath.moveTo(l + cornerLen, b)
        bracketPath.lineTo(l + r, b)
        bracketPath.quadTo(l, b, l, b - r)
        bracketPath.lineTo(l, b - cornerLen)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val bmp = screenshot
        if (bmp != null && !bmp.isRecycled) {
            dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(bmp, null, dstRect, null)
        }

        if (isFinalized && !selectionRect.isEmpty) {
            val save = canvas.save()
            canvas.clipOutPath(spotlightClipPath)
            spotlightDimPaint.alpha = (128 * spotlightAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), spotlightDimPaint)

            // Soft luminous halo behind the selected rectangle
            val r = 14f * density
            selectionHaloPaint.strokeWidth = 22f * density
            selectionHaloPaint.alpha = (28 * spotlightAlpha).toInt()
            canvas.drawRoundRect(selectionRect, r, r, selectionHaloPaint)
            selectionHaloPaint.strokeWidth = 8f * density
            selectionHaloPaint.alpha = (68 * spotlightAlpha).toInt()
            canvas.drawRoundRect(selectionRect, r, r, selectionHaloPaint)

            canvas.restoreToCount(save)
        } else if (width > 0 && height > 0) {
            // Fast 140ms scrim + subtle bottom edge glow (zero RuntimeShader overhead)
            baseScrimPaint.alpha = (28 * entryAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), baseScrimPaint)
            bottomEdgeGlowPaint.alpha = (255 * entryAlpha).toInt()
            canvas.drawRect(0f, height - 96f * density, width.toFloat(), height.toFloat(), bottomEdgeGlowPaint)
        }

        // Fade hand-drawn stroke out cleanly as spotlight & brackets snap in
        val strokeFade = if (isFinalized) (1f - spotlightAlpha).coerceIn(0f, 1f) else 1f
        if (!strokePath.isEmpty && strokeFade > 0.01f) {
            strokeAuraPaint.alpha = (56 * strokeFade).toInt()
            strokeCorePaint.alpha = (248 * strokeFade).toInt()

            canvas.drawPath(strokePath, strokeAuraPaint)
            canvas.drawPath(strokePath, strokeCorePaint)
        }

        if (isFinalized && !selectionRect.isEmpty) {
            bracketPaint.alpha = (255 * spotlightAlpha).toInt()
            canvas.drawPath(bracketPath, bracketPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isFinalized) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x.coerceIn(0f, width.toFloat())
                val y = event.y.coerceIn(0f, height.toFloat())

                resetStroke()
                activePointerId = event.getPointerId(0)
                isDrawing = true
                downX = x
                downY = y
                lastX = x
                lastY = y
                strokePath.moveTo(x, y)
                expandBounds(x, y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDrawing) {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        val x = event.getX(idx).coerceIn(0f, width.toFloat())
                        val y = event.getY(idx).coerceIn(0f, height.toFloat())
                        if (!hasExceededSlop && (abs(x - downX) > touchSlop || abs(y - downY) > touchSlop)) {
                            hasExceededSlop = true
                            onDrawingStarted()
                        }
                        if (hasExceededSlop) {
                            for (h in 0 until event.historySize) {
                                appendStrokePoint(
                                    event.getHistoricalX(idx, h).coerceIn(0f, width.toFloat()),
                                    event.getHistoricalY(idx, h).coerceIn(0f, height.toFloat())
                                )
                            }
                            appendStrokePoint(x, y)
                            postInvalidateOnAnimation()
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                if (event.getPointerId(pointerIndex) == activePointerId) {
                    finishStroke(
                        event.getX(pointerIndex).coerceIn(0f, width.toFloat()),
                        event.getY(pointerIndex).coerceIn(0f, height.toFloat())
                    )
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDrawing) return true
                val idx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                finishStroke(
                    event.getX(idx).coerceIn(0f, width.toFloat()),
                    event.getY(idx).coerceIn(0f, height.toFloat())
                )
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val wasDrawing = hasExceededSlop
                resetStroke()
                if (wasDrawing) onDrawingCancelled()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun appendStrokePoint(x: Float, y: Float) {
        if (!shouldAcceptStrokePoint(lastX, lastY, x, y, minStrokeStepPx)) return
        val midX = (lastX + x) / 2f
        val midY = (lastY + y) / 2f
        strokePath.quadTo(lastX, lastY, midX, midY)
        lastX = x
        lastY = y
        expandBounds(x, y)
    }

    private fun finishStroke(x: Float, y: Float) {
        isDrawing = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        val bmp = screenshot
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0) {
            onDismiss()
            return
        }

        strokePath.lineTo(x, y)
        expandBounds(x, y)

        val selW = maxX - minX
        val selH = maxY - minY
        val classified = classifyGesture(
            hasExceededSlop = hasExceededSlop,
            minX = minX,
            minY = minY,
            maxX = maxX,
            maxY = maxY,
            minSelectionPx = minSelectionPx,
            cropPaddingPx = cropPaddingPx,
            viewW = width.toFloat(),
            viewH = height.toFloat()
        )
        if (classified == null) {
            // Tap-to-select: check AssistStructure on UI thread (zero bitmap copy), else hand off to ioExecutor
            val candidateRect = TapObjectDetector.findCandidateAt(x, y, assistCandidates)
            strokePath.reset()
            isFinalized = true
            if (candidateRect != null) {
                selectionRect.set(candidateRect)
                precomputeSelectionPaths(selectionRect)
                startSpotlightAnimation()
            }
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onSelectionReady(
                SelectionRequest(
                    screenshot = bmp,
                    viewWidth = width,
                    viewHeight = height,
                    rect = candidateRect,
                    tapX = x,
                    tapY = y
                )
            )
            return
        }

        selectionRect.set(classified[0], classified[1], classified[2], classified[3])
        precomputeSelectionPaths(selectionRect)
        isFinalized = true
        startSpotlightAnimation()
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        onSelectionReady(
            SelectionRequest(
                screenshot = bmp,
                viewWidth = width,
                viewHeight = height,
                rect = RectF(selectionRect)
            )
        )
    }

    fun submitFullScreen() {
        if (isFinalized) return
        val bmp = screenshot ?: run {
            onDismiss()
            return
        }
        if (bmp.isRecycled || width <= 0 || height <= 0) {
            onDismiss()
            return
        }
        isFinalized = true
        selectionRect.set(0f, 0f, width.toFloat(), height.toFloat())
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        onSelectionReady(
            SelectionRequest(
                screenshot = bmp,
                viewWidth = width,
                viewHeight = height,
                rect = RectF(selectionRect)
            )
        )
    }

    private fun expandBounds(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }

    companion object {
        /**
         * Filters micro-jitter touch points so quadratic Bezier curves stay silky smooth.
         */
        internal fun shouldAcceptStrokePoint(
            lastX: Float,
            lastY: Float,
            x: Float,
            y: Float,
            minStepPx: Float
        ): Boolean {
            val dx = x - lastX
            val dy = y - lastY
            return (dx * dx + dy * dy) >= (minStepPx * minStepPx)
        }

        /**
         * Pure JVM-testable gesture classifier.
         * Returns FloatArray(left, top, right, bottom) for circle/highlight/underline selections,
         * or null when the gesture is a tap (both dimensions below minSelectionPx or within touch slop).
         */
        internal fun classifyGesture(
            hasExceededSlop: Boolean,
            minX: Float,
            minY: Float,
            maxX: Float,
            maxY: Float,
            minSelectionPx: Float,
            cropPaddingPx: Float,
            viewW: Float,
            viewH: Float
        ): FloatArray? {
            if (!hasExceededSlop) return null
            val selW = maxX - minX
            val selH = maxY - minY
            if (selW < minSelectionPx && selH < minSelectionPx) return null

            var l = minX - cropPaddingPx
            var r = maxX + cropPaddingPx
            var t = minY - cropPaddingPx
            var b = maxY + cropPaddingPx

            // Expand thin underline/highlight strokes so text lines have clean vertical/horizontal context
            if (r - l < minSelectionPx) {
                val cx = (l + r) * 0.5f
                l = cx - minSelectionPx * 0.5f
                r = cx + minSelectionPx * 0.5f
            }
            if (b - t < minSelectionPx) {
                val cy = (t + b) * 0.5f
                t = cy - minSelectionPx * 0.5f
                b = cy + minSelectionPx * 0.5f
            }

            return floatArrayOf(
                l.coerceIn(0f, viewW),
                t.coerceIn(0f, viewH),
                r.coerceIn(0f, viewW),
                b.coerceIn(0f, viewH)
            )
        }
    }
}
