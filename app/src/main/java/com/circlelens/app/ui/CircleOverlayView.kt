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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * Quiet, restrained, 100% hardware-accelerated Circle-to-Search canvas:
 * - Zero LAYER_TYPE_SOFTWARE and zero infinite idle redraws (0% GPU/CPU when idle)
 * - Subtle 180ms scrim + whisper-thin hairline frame on activation
 * - Batched historical MotionEvent Bezier stroke for fluid 120Hz drawing
 * - Hardware-accelerated spotlight cutout + crisp white L-shaped corner brackets
 * - Single-copy HARDWARE bitmap handling for tap-to-select + crop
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

    // Quiet 12% dark scrim so screen content stays bright and legible
    private val baseScrimPaint = Paint().apply {
        color = Color.argb(30, 0, 0, 0)
        style = Paint.Style.FILL
    }

    // Whisper-thin hairline border signaling active capture mode without loud gradients
    private val frameHairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(72, 168, 199, 250)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    // Dimming scrim outside the spotlight cutout when finalized
    private val spotlightDimPaint = Paint().apply {
        color = Color.argb(122, 0, 0, 0)
        style = Paint.Style.FILL
    }

    // Restrained, high-contrast luminous selection stroke (GPU-only, zero BlurMaskFilter)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 138, 180, 248)
        style = Paint.Style.STROKE
        strokeWidth = 7.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Crisp white viewfinder corner brackets
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dstRect = RectF()
    private val frameRect = RectF()
    private val selectionRect = RectF()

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
        entryAlpha = 0f
        spotlightAlpha = 0f

        entryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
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

        // Quiet scrim + hairline frame (static once entryAlpha reaches 1f)
        baseScrimPaint.alpha = (30 * entryAlpha).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), baseScrimPaint)

        val inset = 1f * density
        frameRect.set(inset, inset, width - inset, height - inset)
        frameHairlinePaint.alpha = (72 * entryAlpha).toInt()
        canvas.drawRoundRect(frameRect, 12f * density, 12f * density, frameHairlinePaint)

        // Spotlight cutout: gently dim outside the selected region so it pops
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
            spotlightDimPaint.alpha = (122 * spotlightAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), spotlightDimPaint)
            canvas.restoreToCount(save)
        }

        if (!strokePath.isEmpty) {
            canvas.drawPath(strokePath, haloPaint)
            canvas.drawPath(strokePath, strokePaint)
        }

        if (isFinalized && !selectionRect.isEmpty) {
            drawCornerBrackets(canvas, selectionRect)
        }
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
                        // Consume batched historical points for fluid 120Hz curves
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
            // Single-copy tap-to-select: avoid copying HARDWARE bitmap twice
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
