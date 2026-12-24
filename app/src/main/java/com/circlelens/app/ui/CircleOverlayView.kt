package com.circlelens.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.circlelens.app.R
import kotlin.math.max
import kotlin.math.min

/**
 * Ultra-lightweight native Canvas overlay that freezes the RAM screenshot on screen,
 * lets the user circle any region, and emits the cropped Bitmap on finger lift.
 */
class CircleOverlayView(
    context: Context,
    private val onCropReady: (Bitmap) -> Unit,
    private val onDismiss: () -> Unit
) : View(context) {

    private var screenshot: Bitmap? = null
    private val strokePath = Path()
    private var isDrawing = false

    private var minX = Float.MAX_VALUE
    private var minY = Float.MAX_VALUE
    private var maxX = Float.MIN_VALUE
    private var maxY = Float.MIN_VALUE

    private val density = resources.displayMetrics.density
    private val minSelectionPx = 28f * density
    private val cropPaddingPx = 14f * density

    private val scrimPaint = Paint().apply {
        color = Color.argb(72, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 138, 180, 248)
        style = Paint.Style.STROKE
        strokeWidth = 14f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 24, 24, 28)
        style = Paint.Style.FILL
    }

    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        textAlign = Paint.Align.CENTER
    }

    private val hintText = context.getString(R.string.hint_circle)
    private val dstRect = RectF()
    private val hintRect = RectF()

    fun setScreenshot(bitmap: Bitmap?) {
        screenshot = bitmap
        resetStroke()
        invalidate()
    }

    fun clear() {
        screenshot = null
        resetStroke()
        invalidate()
    }

    private fun resetStroke() {
        strokePath.reset()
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

        // Subtle dark tint so the user immediately sees the screen is paused
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        if (!strokePath.isEmpty) {
            canvas.drawPath(strokePath, glowPaint)
            canvas.drawPath(strokePath, strokePaint)
        } else {
            drawHintPill(canvas)
        }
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(0f, width.toFloat())
        val y = event.y.coerceIn(0f, height.toFloat())

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetStroke()
                isDrawing = true
                strokePath.moveTo(x, y)
                expandBounds(x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDrawing) {
                    strokePath.lineTo(x, y)
                    expandBounds(x, y)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDrawing) return true
                isDrawing = false
                expandBounds(x, y)

                val selW = maxX - minX
                val selH = maxY - minY
                if (selW < minSelectionPx || selH < minSelectionPx) {
                    // Quick tap without circling -> dismiss immediately
                    onDismiss()
                    return true
                }

                val cropped = cropSelection()
                if (cropped != null) {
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
        val bmp = screenshot ?: return null
        if (bmp.isRecycled || width <= 0 || height <= 0) return null

        val scaleX = bmp.width.toFloat() / width.toFloat()
        val scaleY = bmp.height.toFloat() / height.toFloat()

        val left = max(0, ((minX - cropPaddingPx) * scaleX).toInt())
        val top = max(0, ((minY - cropPaddingPx) * scaleY).toInt())
        val right = min(bmp.width, ((maxX + cropPaddingPx) * scaleX).toInt())
        val bottom = min(bmp.height, ((maxY + cropPaddingPx) * scaleY).toInt())

        val cropW = right - left
        val cropH = bottom - top
        if (cropW <= 4 || cropH <= 4) return null

        return Bitmap.createBitmap(bmp, left, top, cropW, cropH)
    }
}
