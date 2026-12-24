package com.circlelens.app.ui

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
import com.circlelens.app.R
import kotlin.math.max
import kotlin.math.min

/**
 * Native Canvas overlay with a smooth Bezier Google/Gemini gradient stroke,
 * rounded spotlight cutout, haptic feedback, and safe Android 13 HARDWARE bitmap cropping.
 */
class CircleOverlayView(
    context: Context,
    private val onCropReady: (Bitmap) -> Unit,
    private val onDismiss: () -> Unit
) : View(context) {

    private var screenshot: Bitmap? = null
    private val strokePath = Path()
    private val spotlightPath = Path()
    private var isDrawing = false

    private var lastX = 0f
    private var lastY = 0f
    private var minX = Float.MAX_VALUE
    private var minY = Float.MAX_VALUE
    private var maxX = Float.MIN_VALUE
    private var maxY = Float.MIN_VALUE

    private val density = resources.displayMetrics.density
    private val minSelectionPx = 28f * density
    private val cropPaddingPx = 16f * density
    private val spotlightCornerPx = 22f * density
    private val closeRadiusPx = 20f * density

    // Google / Gemini signature gradient palette
    private val geminiColors = intArrayOf(
        Color.parseColor("#4285F4"), // Google Blue
        Color.parseColor("#9B72CB"), // Gemini Purple
        Color.parseColor("#D96570"), // Gemini Coral/Red
        Color.parseColor("#F4B400"), // Google Yellow
        Color.parseColor("#34A853")  // Google Green
    )

    private val scrimPaint = Paint().apply {
        color = Color.argb(105, 0, 0, 0)
        style = Paint.Style.FILL
    }

    // Soft outer glow matching the Gemini gradient
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 9f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        alpha = 95
    }

    // Thin, crisp primary gradient line like built-in Circle to Search
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Subtle white inner core for extra crispness
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 24, 24, 28)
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
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val hintText = context.getString(R.string.hint_circle)
    private val dstRect = RectF()
    private val hintRect = RectF()
    private val spotlightRect = RectF()
    private val closeBounds = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                geminiColors,
                null,
                Shader.TileMode.CLAMP
            )
            strokePaint.shader = shader
            glowPaint.shader = shader
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        screenshot = bitmap
        resetStroke()
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        invalidate()
    }

    fun clear() {
        screenshot = null
        resetStroke()
        invalidate()
    }

    private fun resetStroke() {
        strokePath.reset()
        spotlightPath.reset()
        isDrawing = false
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

        // Rounded spotlight cutout: bright inside circled area, dimmed outside
        if (!strokePath.isEmpty && maxX > minX && maxY > minY) {
            spotlightRect.set(
                max(0f, minX - cropPaddingPx),
                max(0f, minY - cropPaddingPx),
                min(width.toFloat(), maxX + cropPaddingPx),
                min(height.toFloat(), maxY + cropPaddingPx)
            )
            spotlightPath.reset()
            spotlightPath.addRoundRect(
                spotlightRect,
                spotlightCornerPx,
                spotlightCornerPx,
                Path.Direction.CW
            )

            val saveCount = canvas.save()
            canvas.clipOutPath(spotlightPath)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            canvas.restoreToCount(saveCount)

            canvas.drawPath(strokePath, glowPaint)
            canvas.drawPath(strokePath, strokePaint)
            canvas.drawPath(strokePath, corePaint)
        } else {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            drawHintPill(canvas)
        }

        drawCloseButton(canvas)
    }

    private fun drawHintPill(canvas: Canvas) {
        val textWidth = hintTextPaint.measureText(hintText)
        val padH = 18f * density
        val padV = 10f * density
        val cx = width / 2f
        val top = 56f * density
        val pillHeight = hintTextPaint.textSize + padV * 2f

        hintRect.set(
            cx - textWidth / 2f - padH,
            top,
            cx + textWidth / 2f + padH,
            top + pillHeight
        )
        canvas.drawRoundRect(hintRect, pillHeight / 2f, pillHeight / 2f, hintBgPaint)
        val baseline = hintRect.centerY() - (hintTextPaint.descent() + hintTextPaint.ascent()) / 2f
        canvas.drawText(hintText, cx, baseline, hintTextPaint)
    }

    private fun drawCloseButton(canvas: Canvas) {
        val cx = width - 36f * density
        val cy = 74f * density
        closeBounds.set(
            cx - closeRadiusPx,
            cy - closeRadiusPx,
            cx + closeRadiusPx,
            cy + closeRadiusPx
        )
        canvas.drawCircle(cx, cy, closeRadiusPx, hintBgPaint)
        val arm = 6.5f * density
        canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, closeCrossPaint)
        canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, closeCrossPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(0f, width.toFloat())
        val y = event.y.coerceIn(0f, height.toFloat())

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (closeBounds.contains(x, y)) {
                    onDismiss()
                    return true
                }
                resetStroke()
                isDrawing = true
                strokePath.moveTo(x, y)
                lastX = x
                lastY = y
                expandBounds(x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDrawing) {
                    // Smooth quadratic Bezier interpolation (no jagged polygonal lines)
                    val midX = (lastX + x) / 2f
                    val midY = (lastY + y) / 2f
                    strokePath.quadTo(lastX, lastY, midX, midY)
                    lastX = x
                    lastY = y
                    expandBounds(x, y)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDrawing) return true
                isDrawing = false
                strokePath.lineTo(x, y)
                expandBounds(x, y)

                val selW = maxX - minX
                val selH = maxY - minY
                if (selW < minSelectionPx || selH < minSelectionPx) {
                    onDismiss()
                    return true
                }

                val cropped = cropSelection()
                if (cropped != null) {
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    onCropReady(cropped)
                } else {
                    onDismiss()
                }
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

    private fun expandBounds(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }

    private fun cropSelection(): Bitmap? {
        val rawBmp = screenshot ?: return null
        if (rawBmp.isRecycled || width <= 0 || height <= 0) return null

        val isHardware = rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            rawBmp
        }

        return try {
            val scaleX = softwareBmp.width.toFloat() / width.toFloat()
            val scaleY = softwareBmp.height.toFloat() / height.toFloat()

            val left = max(0, ((minX - cropPaddingPx) * scaleX).toInt())
            val top = max(0, ((minY - cropPaddingPx) * scaleY).toInt())
            val right = min(softwareBmp.width, ((maxX + cropPaddingPx) * scaleX).toInt())
            val bottom = min(softwareBmp.height, ((maxY + cropPaddingPx) * scaleY).toInt())

            val cropW = right - left
            val cropH = bottom - top
            if (cropW <= 4 || cropH <= 4) null
            else Bitmap.createBitmap(softwareBmp, left, top, cropW, cropH)
        } finally {
            if (isHardware && !softwareBmp.isRecycled) {
                softwareBmp.recycle()
            }
        }
    }
}
