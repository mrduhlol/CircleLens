package com.circlelens.app.ui

import android.animation.ValueAnimator
import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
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

    private var starterProgress = 0f
    private var spotlightAlpha = 0f

    private var starterAnimator: ValueAnimator? = null
    private var spotlightAnimator: ValueAnimator? = null

    // One-shot 650ms GPU AGSL starter bloom (zero idle redraws once settled)
    private val starterShader = RuntimeShader(AGSL_STARTER_BLOOM)
    private val starterPaint = Paint().apply {
        shader = starterShader
    }

    // Spotlight dimming outside the selection (54% dark)
    private val spotlightDimPaint = Paint().apply {
        color = Color.argb(138, 4, 8, 10)
        style = Paint.Style.FILL
    }

    // Multi-pass lush teal-cyan luminous halo radiating behind the selected rectangle
    private val selectionHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2DD4BF")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // 3-layer GPU luminous teal-to-white stroke
    private val strokeOuterBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(54, 45, 212, 191) // #2DD4BF luminous teal
        style = Paint.Style.STROKE
        strokeWidth = 12f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val strokeMidGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 94, 234, 212) // #5EEAD4 bright cyan-teal
        style = Paint.Style.STROKE
        strokeWidth = 5.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val strokeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(252, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Live glowing fingertip pinpoint while drawing
    private val tipBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 45, 212, 191)
        style = Paint.Style.FILL
    }

    private val tipCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    // Bold 4dp pure white rounded L-shaped viewfinder corner brackets
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dstRect = RectF()
    private val selectionRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            starterShader.setFloatUniform("uRes", w.toFloat(), h.toFloat())
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        screenshot = bitmap
        resetStroke()
        startEntryAnimation()
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        invalidate()
    }

    fun setAssistStructure(structure: AssistStructure?) {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val h = if (height > 0) height else resources.displayMetrics.heightPixels
        assistCandidates = TapObjectDetector.extractCandidates(structure, w, h)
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
        starterProgress = 0f
        spotlightAlpha = 0f

        starterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650L
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener {
                starterProgress = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun startSpotlightAnimation() {
        spotlightAnimator?.cancel()
        spotlightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 110L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                spotlightAlpha = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopAnimations() {
        starterAnimator?.cancel()
        starterAnimator = null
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
            spotlightDimPaint.alpha = (138 * spotlightAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), spotlightDimPaint)

            // Lush teal-cyan luminous halo radiating behind the selected rectangle
            val r = 14f * density
            selectionHaloPaint.strokeWidth = 36f * density
            selectionHaloPaint.alpha = (28 * spotlightAlpha).toInt()
            canvas.drawRoundRect(selectionRect, r, r, selectionHaloPaint)
            selectionHaloPaint.strokeWidth = 18f * density
            selectionHaloPaint.alpha = (55 * spotlightAlpha).toInt()
            canvas.drawRoundRect(selectionRect, r, r, selectionHaloPaint)
            selectionHaloPaint.strokeWidth = 7f * density
            selectionHaloPaint.alpha = (95 * spotlightAlpha).toInt()
            canvas.drawRoundRect(selectionRect, r, r, selectionHaloPaint)

            canvas.restoreToCount(save)
        } else if (width > 0 && height > 0) {
            // One-shot GPU AGSL starter bloom along bottom + left/right edges
            starterShader.setFloatUniform("uProgress", starterProgress)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), starterPaint)
        }

        // Fade hand-drawn stroke out cleanly as spotlight & brackets snap in
        val strokeFade = if (isFinalized) (1f - spotlightAlpha).coerceIn(0f, 1f) else 1f
        if (!strokePath.isEmpty && strokeFade > 0.01f) {
            strokeOuterBloomPaint.alpha = (54 * strokeFade).toInt()
            strokeMidGlowPaint.alpha = (165 * strokeFade).toInt()
            strokeCorePaint.alpha = (252 * strokeFade).toInt()

            canvas.drawPath(strokePath, strokeOuterBloomPaint)
            canvas.drawPath(strokePath, strokeMidGlowPaint)
            canvas.drawPath(strokePath, strokeCorePaint)

            if (isDrawing && hasExceededSlop) {
                canvas.drawCircle(lastX, lastY, 7.5f * density, tipBloomPaint)
                canvas.drawCircle(lastX, lastY, 2.8f * density, tipCorePaint)
            }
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

        // Authentic one-shot GPU AGSL starter bloom: lush teal-emerald aura rises from bottom
        // corners along left & right edges, then settles to a quiet resting edge glow.
        private const val AGSL_STARTER_BLOOM = """
            uniform float2 uRes;
            uniform float uProgress;

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / uRes;

                // Bloom intensity peaks around uProgress = 0.35 then gently settles to 0.28
                float rise = smoothstep(0.0, 0.32, uProgress);
                float settle = mix(1.0, 0.30, smoothstep(0.35, 1.0, uProgress));
                float bloom = rise * settle;

                float edgeX = min(uv.x, 1.0 - uv.x);
                float edgeBottom = 1.0 - uv.y;

                // Side edge glow stronger toward the bottom half of the screen
                float sideMask = exp(-edgeX * 14.0) * smoothstep(0.05, 0.92, uv.y);
                // Bottom edge & corner glow
                float bottomMask = exp(-edgeBottom * 7.5);
                float glow = clamp((sideMask * 0.72 + bottomMask * 0.85) * bloom, 0.0, 1.0);

                half3 deepTeal = half3(0.04, 0.38, 0.36);
                half3 brightCyan = half3(0.18, 0.84, 0.76);
                half3 auraColor = mix(deepTeal, brightCyan, half(clamp(glow * 1.15, 0.0, 1.0)));

                // Subtle 14% dark scrim + lush teal aura
                half baseScrim = half(0.14 * rise);
                half alpha = clamp(baseScrim + half(glow * 0.62), 0.0, 0.82);
                half3 outRgb = auraColor * half(glow * 0.85);
                return half4(outRgb, alpha);
            }
        """
    }
}
