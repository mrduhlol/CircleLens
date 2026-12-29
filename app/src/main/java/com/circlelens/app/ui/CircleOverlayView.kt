package com.circlelens.app.ui

import android.animation.ValueAnimator
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * Upgraded "Obsidian & Molten Amber" hardware-accelerated Circle-to-Search canvas:
 * - Zero LAYER_TYPE_SOFTWARE and zero infinite idle redraws (0% GPU/CPU when idle)
 * - Stealth Leica/Nothing viewfinder: quiet obsidian scrim + micro corner calibration ticks
 * - 3-layer GPU incandescent molten gold-to-white laser stroke + live white-hot fingertip pinpoint
 * - 100% pure-brightness spotlight cutout (scrim clipped out of selection) + surgical L-brackets
 * - Single-copy HARDWARE bitmap handling for tap-to-select + batched 120Hz historical touch points
 */
class CircleOverlayView(
    context: Context,
    private val onCropReady: (Bitmap) -> Unit,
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
    private var isFinalized = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private var lastX = 0f
    private var lastY = 0f
    private var minX = Float.MAX_VALUE
    private var minY = Float.MAX_VALUE
    private var maxX = Float.MIN_VALUE
    private var maxY = Float.MIN_VALUE

    private val density = resources.displayMetrics.density
    private val minSelectionPx = 28f * density
    private val cropPaddingPx = 14f * density

    private var entryAlpha = 0f
    private var spotlightAlpha = 0f

    private var entryAnimator: ValueAnimator? = null
    private var spotlightAnimator: ValueAnimator? = null

    // Quiet 15% obsidian scrim
    private val baseScrimPaint = Paint().apply {
        color = Color.argb(38, 6, 8, 12)
        style = Paint.Style.FILL
    }

    // Subtle precision viewfinder micro corner ticks
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        strokeCap = Paint.Cap.ROUND
    }

    // Nothing OS halftone dot-matrix border (precomputed once per size, synced to active app icon)
    private data class BorderDot(val x: Float, val y: Float, val radius: Float, val color: Int, val baseAlpha: Int)
    private var borderDots: List<BorderDot> = emptyList()
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Spotlight dimming outside the selection (52% obsidian)
    private val spotlightDimPaint = Paint().apply {
        color = Color.argb(134, 6, 8, 12)
        style = Paint.Style.FILL
    }

    // 3-layer GPU incandescent molten amber-to-white laser stroke
    private val laserOuterBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(58, 255, 143, 0) // #FF8F00 deep molten amber
        style = Paint.Style.STROKE
        strokeWidth = 12f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val laserMidGoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 255, 179, 0) // #FFB300 molten gold
        style = Paint.Style.STROKE
        strokeWidth = 5.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val laserCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(252, 255, 253, 244) // warm white-hot core
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Live glowing fingertip pinpoint while drawing
    private val tipBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(105, 255, 160, 0)
        style = Paint.Style.FILL
    }

    private val tipCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    // Surgical white viewfinder corner brackets
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFDF6")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dstRect = RectF()
    private val selectionRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            rebuildBorderDots(w, h)
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        screenshot = bitmap
        if (width > 0 && height > 0) {
            rebuildBorderDots(width, height)
        }
        resetStroke()
        startEntryAnimation()
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        invalidate()
    }

    private fun isEmeraldIconActive(): Boolean {
        return try {
            val emeraldAlias = ComponentName(context, "${context.packageName}.LauncherEmerald")
            context.packageManager.getComponentEnabledSetting(emeraldAlias) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } catch (_: Exception) {
            false
        }
    }

    private fun rebuildBorderDots(w: Int, h: Int) {
        val isEmerald = isEmeraldIconActive()
        // Deeper, darker icon color at the outer edge -> lighter, brighter tint inward
        val edgeColor = if (isEmerald) Color.parseColor("#0B5E3C") else Color.parseColor("#1140A8")
        val innerColor = if (isEmerald) Color.parseColor("#6EE7B7") else Color.parseColor("#7DD3FC")

        val step = 8.5f * density
        val bandDepth = 46f * density
        val maxRadius = 3.1f * density
        val minRadius = 0.65f * density

        val dots = ArrayList<BorderDot>(640)
        var y = step * 0.5f
        while (y < h) {
            val distY = min(y, h - y)
            var x = step * 0.5f
            while (x < w) {
                val distX = min(x, w - x)
                val dist = min(distX, distY)
                if (dist < bandDepth) {
                    val t = 1f - (dist / bandDepth) // 1.0 at edge, 0.0 inward
                    val curve = t * t * (3f - 2f * t) // smoothstep
                    val radius = minRadius + (maxRadius - minRadius) * curve
                    val color = lerpColor(innerColor, edgeColor, curve)
                    val alpha = (235f * curve).toInt().coerceIn(0, 235)
                    if (alpha >= 10) {
                        dots.add(BorderDot(x, y, radius, color, alpha))
                    }
                    x += step
                } else {
                    // Jump straight across the clear interior to the right border band
                    val jumpTo = w - bandDepth
                    x = if (jumpTo > x + step) jumpTo else x + step
                }
            }
            y += step
        }
        borderDots = dots
    }

    private fun lerpColor(c0: Int, c1: Int, t: Float): Int {
        val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * t).toInt()
        val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * t).toInt()
        val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * t).toInt()
        return Color.rgb(r, g, b)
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
        entryAlpha = 0f
        spotlightAlpha = 0f

        entryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160L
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
            duration = 120L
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
        selectionRect.setEmpty()
        isDrawing = false
        isFinalized = false
        spotlightAlpha = 0f
        activePointerId = MotionEvent.INVALID_POINTER_ID
        minX = Float.MAX_VALUE
        minY = Float.MAX_VALUE
        maxX = Float.MIN_VALUE
        maxY = Float.MIN_VALUE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val bmp = screenshot
        if (bmp != null && !bmp.isRecycled) {
            dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(bmp, null, dstRect, null)
        }

        // When finalized, clip OUT the selection BEFORE dimming so the object pops at 100% brightness
        if (isFinalized && !selectionRect.isEmpty) {
            spotlightClipPath.reset()
            spotlightClipPath.addRoundRect(
                selectionRect,
                14f * density,
                14f * density,
                Path.Direction.CW
            )
            val save = canvas.save()
            canvas.clipOutPath(spotlightClipPath)
            spotlightDimPaint.alpha = (134 * spotlightAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), spotlightDimPaint)
            canvas.restoreToCount(save)
        } else {
            // Quiet obsidian scrim + Nothing OS halftone dot-matrix border + corner ticks
            baseScrimPaint.alpha = (38 * entryAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), baseScrimPaint)
            drawBorderDots(canvas, entryAlpha)
            drawViewfinderTicks(canvas, entryAlpha)
        }

        // 3-layer molten amber-to-white incandescent laser stroke
        if (!strokePath.isEmpty) {
            canvas.drawPath(strokePath, laserOuterBloomPaint)
            canvas.drawPath(strokePath, laserMidGoldPaint)
            canvas.drawPath(strokePath, laserCorePaint)

            // Live white-hot glowing laser tip while drawing
            if (isDrawing) {
                canvas.drawCircle(lastX, lastY, 7.5f * density, tipBloomPaint)
                canvas.drawCircle(lastX, lastY, 2.8f * density, tipCorePaint)
            }
        }

        if (isFinalized && !selectionRect.isEmpty) {
            drawCornerBrackets(canvas, selectionRect)
        }
    }

    private fun drawBorderDots(canvas: Canvas, alpha: Float) {
        if (alpha <= 0.01f || borderDots.isEmpty()) return
        for (i in 0 until borderDots.size) {
            val d = borderDots[i]
            dotPaint.color = d.color
            dotPaint.alpha = (d.baseAlpha * alpha).toInt()
            canvas.drawCircle(d.x, d.y, d.radius, dotPaint)
        }
    }

    private fun drawViewfinderTicks(canvas: Canvas, alpha: Float) {
        val margin = 16f * density
        val len = 10f * density
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= margin * 2 || h <= margin * 2) return

        tickPaint.alpha = (110 * alpha).toInt()
        // Top-left
        canvas.drawLine(margin, margin + len, margin, margin, tickPaint)
        canvas.drawLine(margin, margin, margin + len, margin, tickPaint)
        // Top-right
        canvas.drawLine(w - margin - len, margin, w - margin, margin, tickPaint)
        canvas.drawLine(w - margin, margin, w - margin, margin + len, tickPaint)
        // Bottom-right
        canvas.drawLine(w - margin, h - margin - len, w - margin, h - margin, tickPaint)
        canvas.drawLine(w - margin - len, h - margin, w - margin, h - margin, tickPaint)
        // Bottom-left
        canvas.drawLine(margin, h - margin - len, margin, h - margin, tickPaint)
        canvas.drawLine(margin, h - margin, margin + len, h - margin, tickPaint)
    }

    private fun drawCornerBrackets(canvas: Canvas, rect: RectF) {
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

        canvas.drawPath(bracketPath, bracketPaint)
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
                onDrawingStarted()
                strokePath.moveTo(x, y)
                lastX = x
                lastY = y
                expandBounds(x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDrawing) {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        for (h in 0 until event.historySize) {
                            appendStrokePoint(
                                event.getHistoricalX(idx, h).coerceIn(0f, width.toFloat()),
                                event.getHistoricalY(idx, h).coerceIn(0f, height.toFloat())
                            )
                        }
                        appendStrokePoint(
                            event.getX(idx).coerceIn(0f, width.toFloat()),
                            event.getY(idx).coerceIn(0f, height.toFloat())
                        )
                        postInvalidateOnAnimation()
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
                resetStroke()
                onDrawingCancelled()
                onDismiss()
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
        strokePath.lineTo(x, y)
        expandBounds(x, y)

        val selW = maxX - minX
        val selH = maxY - minY
        if (selW < minSelectionPx || selH < minSelectionPx) {
            handleTapToSelect(x, y)
            return
        }

        selectionRect.set(
            max(0f, minX - cropPaddingPx),
            max(0f, minY - cropPaddingPx),
            min(width.toFloat(), maxX + cropPaddingPx),
            min(height.toFloat(), maxY + cropPaddingPx)
        )
        isFinalized = true
        startSpotlightAnimation()

        val cropped = cropRectFromRaw(selectionRect)
        if (cropped != null) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onCropReady(cropped)
        } else {
            onDismiss()
        }
    }

    private fun handleTapToSelect(x: Float, y: Float) {
        val rawBmp = screenshot
        val isHardware = rawBmp != null && !rawBmp.isRecycled && rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) rawBmp!!.copy(Bitmap.Config.ARGB_8888, false) else rawBmp

        val cropped: Bitmap? = try {
            val detected = TapObjectDetector.detectAt(
                tapX = x,
                tapY = y,
                viewW = width,
                viewH = height,
                bitmap = softwareBmp,
                candidates = assistCandidates
            )
            if (detected != null && softwareBmp != null && !softwareBmp.isRecycled) {
                strokePath.reset()
                selectionRect.set(detected)
                isFinalized = true
                startSpotlightAnimation()
                cropFromSoftwareBitmap(softwareBmp, detected)
            } else {
                null
            }
        } finally {
            if (isHardware && softwareBmp != null && !softwareBmp.isRecycled) {
                softwareBmp.recycle()
            }
        }

        if (cropped != null) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onCropReady(cropped)
        } else {
            resetStroke()
            onDrawingCancelled()
            invalidate()
        }
    }

    fun submitFullScreen() {
        val rawBmp = screenshot ?: run {
            onDismiss()
            return
        }
        if (rawBmp.isRecycled) {
            onDismiss()
            return
        }
        isFinalized = true
        selectionRect.set(0f, 0f, width.toFloat(), height.toFloat())
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        val copy = rawBmp.copy(Bitmap.Config.ARGB_8888, false)
        if (copy != null) {
            onCropReady(copy)
        } else {
            onDismiss()
        }
    }

    private fun expandBounds(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }

    private fun cropRectFromRaw(rect: RectF): Bitmap? {
        val rawBmp = screenshot ?: return null
        if (rawBmp.isRecycled || width <= 0 || height <= 0) return null

        val isHardware = rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            rawBmp
        }

        return try {
            cropFromSoftwareBitmap(softwareBmp, rect)
        } finally {
            if (isHardware && !softwareBmp.isRecycled) {
                softwareBmp.recycle()
            }
        }
    }

    private fun cropFromSoftwareBitmap(softwareBmp: Bitmap, rect: RectF): Bitmap? {
        if (softwareBmp.isRecycled || width <= 0 || height <= 0) return null
        val scaleX = softwareBmp.width.toFloat() / width.toFloat()
        val scaleY = softwareBmp.height.toFloat() / height.toFloat()

        val left = max(0, (rect.left * scaleX).toInt())
        val top = max(0, (rect.top * scaleY).toInt())
        val right = min(softwareBmp.width, (rect.right * scaleX).toInt())
        val bottom = min(softwareBmp.height, (rect.bottom * scaleY).toInt())

        val cropW = right - left
        val cropH = bottom - top
        return if (cropW <= 4 || cropH <= 4) null
        else Bitmap.createBitmap(softwareBmp, left, top, cropW, cropH)
    }
}
