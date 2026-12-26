package com.circlelens.app.ui

import android.animation.ValueAnimator
import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * 100% GPU hardware-accelerated Circle-to-Search canvas:
 * - Zero LAYER_TYPE_SOFTWARE / zero BlurMaskFilter (runs at native 120Hz)
 * - Android 13+ AGSL RuntimeShader for upward activation shimmer + breathing Gemini edge aura
 * - Multi-pass GPU luminous Bezier stroke + bright white core
 * - Hardware-accelerated spotlight cutout (dims outside selection) + L-shaped corner brackets
 * - Tap-to-select via AssistStructure + bitmap border fallback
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

    private var sweepProgress = 0f
    private var shaderTime = 0f
    private var spotlightAlpha = 0f

    private var sweepAnimator: ValueAnimator? = null
    private var auraAnimator: ValueAnimator? = null
    private var spotlightAnimator: ValueAnimator? = null

    private val auraShader = RuntimeShader(AGSL_GEMINI_AURA)
    private val auraPaint = Paint().apply {
        shader = auraShader
    }

    private var strokeShader: LinearGradient? = null
    private val strokeMatrix = Matrix()

    private val geminiColors = intArrayOf(
        Color.parseColor("#4285F4"), // Google Blue
        Color.parseColor("#9B72CB"), // Gemini Purple
        Color.parseColor("#D96570"), // Coral
        Color.parseColor("#F4B400"), // Yellow
        Color.parseColor("#34A853"), // Green
        Color.parseColor("#4285F4")
    )

    // Dimming scrim outside the spotlight cutout when finalized
    private val spotlightDimPaint = Paint().apply {
        color = Color.argb(140, 0, 0, 0)
        style = Paint.Style.FILL
    }

    // GPU multi-pass luminous trail (no BlurMaskFilter needed)
    private val haloWidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 18f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        alpha = 45
    }

    private val haloMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 9f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        alpha = 110
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Crisp white Lens viewfinder corner brackets
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dstRect = RectF()
    private val selectionRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            auraShader.setFloatUniform("uRes", w.toFloat(), h.toFloat())
            val shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                geminiColors,
                null,
                Shader.TileMode.CLAMP
            )
            strokeShader = shader
            haloWidePaint.shader = shader
            haloMidPaint.shader = shader
            strokePaint.shader = shader
        }
    }

    fun setScreenshot(bitmap: Bitmap?) {
        screenshot = bitmap
        resetStroke()
        startActivationAnimations()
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

    private fun startActivationAnimations() {
        stopAnimations()
        sweepProgress = 0f
        spotlightAlpha = 0f

        sweepAnimator = ValueAnimator.ofFloat(0f, 1.35f).apply {
            duration = 520L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                sweepProgress = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }

        auraAnimator = ValueAnimator.ofFloat(0f, 6.283185f).apply {
            duration = 4200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                shaderTime = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun startSpotlightAnimation() {
        spotlightAnimator?.cancel()
        spotlightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                spotlightAlpha = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopAnimations() {
        sweepAnimator?.cancel()
        sweepAnimator = null
        auraAnimator?.cancel()
        auraAnimator = null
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

        // GPU AGSL shader: subtle dim + breathing Gemini edge aura + upward activation shimmer
        if (width > 0 && height > 0) {
            auraShader.setFloatUniform("uTime", shaderTime)
            auraShader.setFloatUniform("uSweep", sweepProgress)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), auraPaint)
        }

        // Spotlight cutout: dim everything outside the selected region so it pops
        if (isFinalized && !selectionRect.isEmpty) {
            spotlightClipPath.reset()
            spotlightClipPath.addRoundRect(
                selectionRect,
                16f * density,
                16f * density,
                Path.Direction.CW
            )
            val save = canvas.save()
            canvas.clipOutPath(spotlightClipPath)
            spotlightDimPaint.alpha = (145 * spotlightAlpha).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), spotlightDimPaint)
            canvas.restoreToCount(save)
        }

        // GPU multi-pass glowing stroke
        if (!strokePath.isEmpty) {
            strokeShader?.let { shader ->
                strokeMatrix.reset()
                strokeMatrix.setRotate(shaderTime * 57.3f, width / 2f, height / 2f)
                shader.setLocalMatrix(strokeMatrix)
            }
            canvas.drawPath(strokePath, haloWidePaint)
            canvas.drawPath(strokePath, haloMidPaint)
            canvas.drawPath(strokePath, strokePaint)
            canvas.drawPath(strokePath, corePaint)
        }

        // Crisp white L-shaped Lens viewfinder brackets
        if (isFinalized && !selectionRect.isEmpty) {
            drawCornerBrackets(canvas, selectionRect)
        }
    }

    private fun drawCornerBrackets(canvas: Canvas, rect: RectF) {
        val cornerLen = min(22f * density, min(rect.width(), rect.height()) * 0.35f)
        val r = min(14f * density, cornerLen * 0.65f)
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
                onDrawingCancelled()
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
            val detected = detectTapWithSafeBitmap(x, y)
            if (detected != null) {
                strokePath.reset()
                selectionRect.set(detected)
                isFinalized = true
                startSpotlightAnimation()

                val cropped = cropRect(detected)
                if (cropped != null) {
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    onCropReady(cropped)
                    return
                }
            }
            resetStroke()
            onDrawingCancelled()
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
        startSpotlightAnimation()

        val cropped = cropRect(selectionRect)
        if (cropped != null) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onCropReady(cropped)
        } else {
            onDismiss()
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

    private fun detectTapWithSafeBitmap(x: Float, y: Float): RectF? {
        val rawBmp = screenshot
        val isHardware = rawBmp != null && !rawBmp.isRecycled && rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) rawBmp!!.copy(Bitmap.Config.ARGB_8888, false) else rawBmp
        return try {
            TapObjectDetector.detectAt(
                tapX = x,
                tapY = y,
                viewW = width,
                viewH = height,
                bitmap = softwareBmp,
                candidates = assistCandidates
            )
        } finally {
            if (isHardware && softwareBmp != null && !softwareBmp.isRecycled) {
                softwareBmp.recycle()
            }
        }
    }

    private fun expandBounds(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }

    private fun cropRect(rect: RectF): Bitmap? {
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

            val left = max(0, (rect.left * scaleX).toInt())
            val top = max(0, (rect.top * scaleY).toInt())
            val right = min(softwareBmp.width, (rect.right * scaleX).toInt())
            val bottom = min(softwareBmp.height, (rect.bottom * scaleY).toInt())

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

    companion object {
        // Android 13+ AGSL GPU shader: subtle scrim + breathing Gemini edge aura + upward shimmer wave
        private const val AGSL_GEMINI_AURA = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uSweep;

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / uRes;

                // Distance from nearest screen edge (0 at edge, 0.5 at center)
                float edgeDist = min(min(uv.x, 1.0 - uv.x), min(uv.y, 1.0 - uv.y));

                // Smoothly rotating Gemini palette along the perimeter
                float angle = atan(uv.y - 0.5, uv.x - 0.5) + uTime;
                float t1 = 0.5 + 0.5 * sin(angle);
                float t2 = 0.5 + 0.5 * cos(angle * 1.3 - 1.2);

                half3 blue = half3(0.259, 0.522, 0.957);
                half3 purple = half3(0.608, 0.447, 0.796);
                half3 coral = half3(0.851, 0.396, 0.439);
                half3 gold = half3(0.957, 0.706, 0.0);

                half3 grad = mix(mix(blue, purple, half(t1)), mix(coral, gold, half(t2)), half(0.45));

                // Soft breathing edge aura
                float edgeMask = exp(-edgeDist * 26.0) * 0.52;

                // Upward activation shimmer wave (sweeps from y=1.0 up to y=0.0)
                float waveY = 1.0 - uSweep;
                float waveBand = exp(-pow((uv.y - waveY) * 8.5, 2.0)) * smoothstep(1.35, 0.85, uSweep) * 0.28;

                // Very subtle dark tint so content stays crisp
                half3 color = grad * half(edgeMask + waveBand);
                half alpha = half(clamp(0.10 + edgeMask * 0.85 + waveBand * 0.75, 0.0, 0.85));
                return half4(color, alpha);
            }
        """
    }
}
