package com.circlelens.app.ui

import android.animation.ValueAnimator
import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.circlelens.app.R
import kotlin.math.max
import kotlin.math.min

/**
 * Polished Circle-to-Search overlay:
 * - Animated Gemini-gradient edge glow with smooth 120ms entry fade
 * - Silky Bezier stroke with optical BlurMaskFilter glow + crisp white core
 * - True L-shaped Lens viewfinder corner brackets on selection
 * - Safe Android 13+ HARDWARE bitmap handling (converted once, recycled cleanly)
 * - WindowInsets-aware close button, hint pill, and "Full screen" quick action
 * - Multi-touch pointer tracking and forgiving tap-to-retry
 */
class CircleOverlayView(
    context: Context,
    private val onCropReady: (Bitmap) -> Unit,
    private val onDismiss: () -> Unit
) : View(context) {

    private var screenshot: Bitmap? = null
    private var ownsScreenshotCopy = false
    private var assistCandidates: List<TapObjectDetector.Candidate> = emptyList()

    private val strokePath = Path()
    private val bracketPath = Path()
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
    private val cropPaddingPx = 16f * density
    private val closeRadiusPx = 19f * density

    private var insetTop = (40f * density).toInt()
    private var insetBottom = (24f * density).toInt()
    private var insetRight = 0

    private var entryAlpha = 1f
    private var hintAlpha = 1f
    private var glowAngle = 0f

    private var entryAnimator: ValueAnimator? = null
    private var hintAnimator: ValueAnimator? = null
    private var glowAnimator: ValueAnimator? = null

    private var gradientShader: LinearGradient? = null
    private val gradientMatrix = Matrix()

    private val geminiColors = intArrayOf(
        Color.parseColor("#4285F4"), // Google Blue
        Color.parseColor("#9B72CB"), // Gemini Purple
        Color.parseColor("#D96570"), // Coral
        Color.parseColor("#F4B400"), // Yellow
        Color.parseColor("#34A853"), // Green
        Color.parseColor("#4285F4")  // Wrap smoothly
    )

    // Very light tint so the screen stays bright and natural
    private val scrimPaint = Paint().apply {
        color = Color.argb(45, 0, 0, 0)
        style = Paint.Style.FILL
    }

    // Subtle Gemini gradient glow around the screen border
    private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        maskFilter = BlurMaskFilter(12f * density, BlurMaskFilter.Blur.NORMAL)
    }

    // Soft optical outer halo for the finger trail
    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        maskFilter = BlurMaskFilter(8f * density, BlurMaskFilter.Blur.NORMAL)
    }

    // Crisp thin Gemini-gradient stroke
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Bright white inner filament for that built-in Google Lens feel
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Clean white Lens viewfinder corner brackets shown on finger lift
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 20, 22, 26)
        style = Paint.Style.FILL
    }

    private val actionBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 36, 44, 58)
        style = Paint.Style.FILL
    }

    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        textAlign = Paint.Align.CENTER
    }

    private val closeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val hintText = context.getString(R.string.hint_circle)
    private val fullScreenText = context.getString(R.string.action_full_screen)
    private val dstRect = RectF()
    private val hintRect = RectF()
    private val fullScreenBounds = RectF()
    private val selectionRect = RectF()
    private val closeBounds = RectF()

    init {
        // Software layer ensures BlurMaskFilter renders cleanly on all Android 13+ GPUs
        setLayerType(LAYER_TYPE_SOFTWARE, null)

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            insetTop = max(bars.top, (24f * density).toInt())
            insetBottom = max(bars.bottom, (16f * density).toInt())
            insetRight = bars.right
            invalidate()
            insets
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                geminiColors,
                null,
                Shader.TileMode.CLAMP
            )
            gradientShader = shader
            edgeGlowPaint.shader = shader
            outerGlowPaint.shader = shader
            strokePaint.shader = shader
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        recycleOwnedScreenshot()
        if (bitmap != null && !bitmap.isRecycled) {
            if (bitmap.config == Bitmap.Config.HARDWARE) {
                screenshot = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ownsScreenshotCopy = true
            } else {
                screenshot = bitmap
                ownsScreenshotCopy = false
            }
        } else {
            screenshot = null
            ownsScreenshotCopy = false
        }

        resetStroke()
        hintAlpha = 1f
        startEntryAndGlowAnimations()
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
        recycleOwnedScreenshot()
        screenshot = null
        assistCandidates = emptyList()
        resetStroke()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stopAnimations()
        super.onDetachedFromWindow()
    }

    private fun recycleOwnedScreenshot() {
        if (ownsScreenshotCopy) {
            screenshot?.let { if (!it.isRecycled) it.recycle() }
        }
        ownsScreenshotCopy = false
    }

    private fun startEntryAndGlowAnimations() {
        stopAnimations()

        entryAlpha = 0f
        entryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 120L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                entryAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }

        glowAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                glowAngle = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun fadeHintOut() {
        if (hintAlpha <= 0f) return
        hintAnimator?.cancel()
        hintAnimator = ValueAnimator.ofFloat(hintAlpha, 0f).apply {
            duration = 110L
            addUpdateListener {
                hintAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimations() {
        entryAnimator?.cancel()
        entryAnimator = null
        hintAnimator?.cancel()
        hintAnimator = null
        glowAnimator?.cancel()
        glowAnimator = null
    }

    private fun resetStroke() {
        strokePath.reset()
        selectionRect.setEmpty()
        isDrawing = false
        isFinalized = false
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

        // Apply animated gradient rotation for edge glow
        gradientShader?.let { shader ->
            gradientMatrix.reset()
            gradientMatrix.setRotate(glowAngle, width / 2f, height / 2f)
            shader.setLocalMatrix(gradientMatrix)
        }

        // Light scrim + subtle animated Gemini edge glow
        scrimPaint.alpha = (45 * entryAlpha).toInt()
        edgeGlowPaint.alpha = (255 * entryAlpha).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), edgeGlowPaint)

        if (!strokePath.isEmpty) {
            canvas.drawPath(strokePath, outerGlowPaint)
            canvas.drawPath(strokePath, strokePaint)
            canvas.drawPath(strokePath, corePaint)
        }

        if (isFinalized && !selectionRect.isEmpty) {
            drawCornerBrackets(canvas, selectionRect)
        }

        if (hintAlpha > 0.01f) {
            drawBottomControls(canvas, hintAlpha * entryAlpha)
        }

        drawCloseButton(canvas, entryAlpha)
    }

    private fun drawCornerBrackets(canvas: Canvas, rect: RectF) {
        val cornerLen = min(22f * density, min(rect.width(), rect.height()) * 0.35f)
        val r = min(14f * density, cornerLen * 0.65f)
        val l = rect.left
        val t = rect.top
        val ri = rect.right
        val b = rect.bottom

        bracketPath.reset()
        // Top-left
        bracketPath.moveTo(l, t + cornerLen)
        bracketPath.lineTo(l, t + r)
        bracketPath.quadTo(l, t, l + r, t)
        bracketPath.lineTo(l + cornerLen, t)
        // Top-right
        bracketPath.moveTo(ri - cornerLen, t)
        bracketPath.lineTo(ri - r, t)
        bracketPath.quadTo(ri, t, ri, t + r)
        bracketPath.lineTo(ri, t + cornerLen)
        // Bottom-right
        bracketPath.moveTo(ri, b - cornerLen)
        bracketPath.lineTo(ri, b - r)
        bracketPath.quadTo(ri, b, ri - r, b)
        bracketPath.lineTo(ri - cornerLen, b)
        // Bottom-left
        bracketPath.moveTo(l + cornerLen, b)
        bracketPath.lineTo(l + r, b)
        bracketPath.quadTo(l, b, l, b - r)
        bracketPath.lineTo(l, b - cornerLen)

        canvas.drawPath(bracketPath, bracketPaint)
    }

    private fun drawBottomControls(canvas: Canvas, alpha: Float) {
        val padH = 16f * density
        val padV = 10f * density
        val gap = 10f * density
        val pillHeight = hintTextPaint.textSize + padV * 2f

        val hintW = hintTextPaint.measureText(hintText) + padH * 2f
        val fullW = hintTextPaint.measureText(fullScreenText) + padH * 2f
        val totalW = hintW + gap + fullW

        val startX = (width - totalW) / 2f
        val top = height - insetBottom - pillHeight - 20f * density

        pillBgPaint.alpha = (195 * alpha).toInt()
        actionBgPaint.alpha = (215 * alpha).toInt()
        hintTextPaint.alpha = (255 * alpha).toInt()

        hintRect.set(startX, top, startX + hintW, top + pillHeight)
        canvas.drawRoundRect(hintRect, pillHeight / 2f, pillHeight / 2f, pillBgPaint)
        val baseline = hintRect.centerY() - (hintTextPaint.descent() + hintTextPaint.ascent()) / 2f
        canvas.drawText(hintText, hintRect.centerX(), baseline, hintTextPaint)

        val fullLeft = hintRect.right + gap
        fullScreenBounds.set(fullLeft, top, fullLeft + fullW, top + pillHeight)
        canvas.drawRoundRect(fullScreenBounds, pillHeight / 2f, pillHeight / 2f, actionBgPaint)
        canvas.drawText(fullScreenText, fullScreenBounds.centerX(), baseline, hintTextPaint)
    }

    private fun drawCloseButton(canvas: Canvas, alpha: Float) {
        val cx = width - insetRight - 34f * density
        val cy = insetTop + 28f * density
        closeBounds.set(
            cx - closeRadiusPx,
            cy - closeRadiusPx,
            cx + closeRadiusPx,
            cy + closeRadiusPx
        )
        pillBgPaint.alpha = (195 * alpha).toInt()
        closeCrossPaint.alpha = (255 * alpha).toInt()
        canvas.drawCircle(cx, cy, closeRadiusPx, pillBgPaint)
        val arm = 6f * density
        canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, closeCrossPaint)
        canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, closeCrossPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isFinalized) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x.coerceIn(0f, width.toFloat())
                val y = event.y.coerceIn(0f, height.toFloat())

                if (closeBounds.contains(x, y)) {
                    onDismiss()
                    return true
                }
                if (hintAlpha > 0.5f && fullScreenBounds.contains(x, y)) {
                    submitFullScreen()
                    return true
                }

                resetStroke()
                activePointerId = event.getPointerId(0)
                isDrawing = true
                fadeHintOut()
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
                        val x = event.getX(idx).coerceIn(0f, width.toFloat())
                        val y = event.getY(idx).coerceIn(0f, height.toFloat())
                        val midX = (lastX + x) / 2f
                        val midY = (lastY + y) / 2f
                        strokePath.quadTo(lastX, lastY, midX, midY)
                        lastX = x
                        lastY = y
                        expandBounds(x, y)
                        invalidate()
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
                onDismiss()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun finishStroke(x: Float, y: Float) {
        isDrawing = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        strokePath.lineTo(x, y)
        expandBounds(x, y)

        val selW = maxX - minX
        val selH = maxY - minY
        if (selW < minSelectionPx || selH < minSelectionPx) {
            // Tap-to-select: detect the full image/object at the tapped point
            val detected = TapObjectDetector.detectAt(
                tapX = x,
                tapY = y,
                viewW = width,
                viewH = height,
                bitmap = screenshot,
                candidates = assistCandidates
            )
            if (detected != null) {
                strokePath.reset()
                selectionRect.set(detected)
                isFinalized = true
                invalidate()

                val cropped = cropRect(detected)
                if (cropped != null) {
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    onCropReady(cropped)
                    return
                }
            }
            resetStroke()
            hintAlpha = 1f
            invalidate()
            return
        }

        selectionRect.set(
            max(0f, minX - cropPaddingPx),
            max(0f, minY - cropPaddingPx),
            min(width.toFloat(), maxX + cropPaddingPx),
            min(height.toFloat(), maxY + cropPaddingPx)
        )
        isFinalized = true
        invalidate()

        val cropped = cropRect(selectionRect)
        if (cropped != null) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onCropReady(cropped)
        } else {
            onDismiss()
        }
    }

    private fun submitFullScreen() {
        val bmp = screenshot ?: run {
            onDismiss()
            return
        }
        if (bmp.isRecycled) {
            onDismiss()
            return
        }
        isFinalized = true
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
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

    private fun cropRect(rect: RectF): Bitmap? {
        val bmp = screenshot ?: return null
        if (bmp.isRecycled || width <= 0 || height <= 0) return null

        val scaleX = bmp.width.toFloat() / width.toFloat()
        val scaleY = bmp.height.toFloat() / height.toFloat()

        val left = max(0, (rect.left * scaleX).toInt())
        val top = max(0, (rect.top * scaleY).toInt())
        val right = min(bmp.width, (rect.right * scaleX).toInt())
        val bottom = min(bmp.height, (rect.bottom * scaleY).toInt())

        val cropW = right - left
        val cropH = bottom - top
        return if (cropW <= 4 || cropH <= 4) null
        else Bitmap.createBitmap(bmp, left, top, cropW, cropH)
    }
}
