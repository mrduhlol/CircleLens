package com.circlelens.app.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import com.circlelens.app.R
import com.circlelens.app.lens.LensLauncher
import com.circlelens.app.ui.CircleOverlayContainer
import com.circlelens.app.ui.SelectionRequest
import com.circlelens.app.ui.TapObjectDetector
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.min

/**
 * Hosts the instant full-screen overlay when the user long-presses the power button.
 * Performs ALL HARDWARE bitmap copying, tap-border scanning, cropping, JPEG encoding,
 * and PackageManager intent resolution off the main thread on ioExecutor.
 */
class CircleLensSession(context: Context) : VoiceInteractionSession(context) {

    private var overlayView: CircleOverlayContainer? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isDestroyed = false
    private val launchGate = SessionLaunchGate()
    internal val stageTimings = StageTimings()
    private val cropFilterPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun onCreate() {
        super.onCreate()
        window?.window?.apply {
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            attributes = attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            setDecorFitsSystemWindows(false)
            // Prevent Android from playing a full-screen Activity/app-switch animation on dismiss
            setWindowAnimations(0)
        }
    }

    override fun onCreateContentView(): View {
        val view = CircleOverlayContainer(
            context = context,
            onSelectionReady = { request ->
                if (isDestroyed || ioExecutor.isShutdown) return@CircleOverlayContainer
                stageTimings.selectionCompleteNs = System.nanoTime()
                val token = launchGate.acquireToken()
                val inPlacePreview = LensLauncher.isInPlacePreviewEnabled(context)
                ioExecutor.execute {
                    if (isDestroyed || !launchGate.isTokenCurrent(token)) return@execute
                    val result = processSelectionOffThread(request, token, keepPreviewBitmap = inPlacePreview)
                    if (isDestroyed || !launchGate.isTokenCurrent(token)) {
                        result.preview?.let(::recycleBitmap)
                        return@execute
                    }
                    val posted = mainHandler.post {
                        if (isDestroyed || !launchGate.isTokenCurrent(token)) {
                            result.preview?.let(::recycleBitmap)
                            return@post
                        }
                        if (inPlacePreview) {
                            val preview = result.preview
                            val overlay = overlayView
                            if (preview == null || preview.isRecycled || overlay == null) {
                                preview?.let(::recycleBitmap)
                                showSelectionError()
                                return@post
                            }
                            // No JPEG, package resolution or third-party grants before explicit tap.
                            overlay.showPreviewSheet(
                                cropped = preview,
                                onOpenInLens = { ownedBitmap -> exportExplicitly(ownedBitmap, token) }
                            )
                            stageTimings.sheetVisibleNs = System.nanoTime()
                        } else {
                            if (result.candidates.isEmpty()) {
                                showSelectionError()
                                return@post
                            }
                            if (launchGate.tryCommitLaunch(token)) {
                                LensLauncher.launchCandidateIntents(context, result.candidates)
                                windUp()
                            }
                        }
                    }
                    if (!posted) result.preview?.let(::recycleBitmap)
                }
            },
            onDismiss = {
                windUp()
            },
            onSelectionInvalidated = { launchGate.cancelActive() }
        )
        overlayView = view
        return view
    }

    private fun processSelectionOffThread(
        req: SelectionRequest,
        token: Long,
        keepPreviewBitmap: Boolean
    ): SelectionOutcome<Bitmap, android.content.Intent> {
        val rawBmp = req.screenshot
        if (rawBmp.isRecycled || req.viewWidth <= 0 || req.viewHeight <= 0) {
            return SelectionOutcome(null, emptyList())
        }
        if (!launchGate.isTokenCurrent(token)) return SelectionOutcome(null, emptyList())

        val isHardware = rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return SelectionOutcome(null, emptyList())
        } else {
            rawBmp
        }

        var cropped: Bitmap? = null
        var ownedPreview: Bitmap? = null
        return try {
            if (!launchGate.isTokenCurrent(token)) return SelectionOutcome(null, emptyList())
            val rect: RectF = req.rect ?: TapObjectDetector.detectAt(
                tapX = req.tapX,
                tapY = req.tapY,
                viewW = req.viewWidth,
                viewH = req.viewHeight,
                bitmap = softwareBmp,
                candidates = emptyList()
            ) ?: return SelectionOutcome(null, emptyList())

            val bounds = computeCropBounds(
                rectLeft = rect.left,
                rectTop = rect.top,
                rectRight = rect.right,
                rectBottom = rect.bottom,
                viewW = req.viewWidth,
                viewH = req.viewHeight,
                bmpW = softwareBmp.width,
                bmpH = softwareBmp.height
            ) ?: return SelectionOutcome(null, emptyList())

            if (!launchGate.isTokenCurrent(token)) return SelectionOutcome(null, emptyList())
            cropped = cropAndScale(softwareBmp, bounds)
            stageTimings.cropReadyNs = System.nanoTime()
            val crop = cropped ?: return SelectionOutcome(null, emptyList())
            routeSelection(
                inPlacePreview = keepPreviewBitmap,
                createPreview = {
                    // cropAndScale always returns an independent owned bitmap (<= 1080px).
                    ownedPreview = crop.also { cropped = null }
                    ownedPreview
                },
                prepareExternal = { prepareExternal(crop, token) }
            )
        } catch (_: Exception) {
            ownedPreview?.let { if (!it.isRecycled) it.recycle() }
            SelectionOutcome(null, emptyList())
        } finally {
            if (cropped != null && cropped !== rawBmp && cropped !== softwareBmp && !cropped!!.isRecycled) {
                cropped!!.recycle()
            }
            if (isHardware && !softwareBmp.isRecycled) softwareBmp.recycle()
        }
    }

    private fun cropAndScale(softwareBmp: Bitmap, bounds: IntArray): Bitmap? {
        val left = bounds[0]
        val top = bounds[1]
        val cropW = bounds[2]
        val cropH = bounds[3]
        val (targetW, targetH) = LensLauncher.computeScaledDimensions(cropW, cropH)
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(out)
            canvas.drawBitmap(
                softwareBmp,
                Rect(left, top, left + cropW, top + cropH),
                Rect(0, 0, targetW, targetH),
                cropFilterPaint
            )
            out
        } catch (t: Throwable) {
            if (!out.isRecycled) out.recycle()
            throw t
        }
    }

    private fun recycleBitmap(bitmap: Bitmap) {
        if (!bitmap.isRecycled) bitmap.recycle()
    }

    private fun showSelectionError() {
        Toast.makeText(context, "Could not capture selection — try circling a larger area.", Toast.LENGTH_SHORT).show()
        windUp()
    }

    private fun prepareExternal(bitmap: Bitmap, token: Long): List<android.content.Intent> {
        if (isDestroyed || !launchGate.isTokenCurrent(token)) return emptyList()
        val uri = LensLauncher.writeTempCrop(context, bitmap) ?: return emptyList()
        if (isDestroyed || !launchGate.isTokenCurrent(token)) return emptyList()
        val candidates = LensLauncher.resolveCandidateIntents(context, uri)
        stageTimings.exportReadyNs = System.nanoTime()
        return candidates
    }

    /** The preview sheet passes ownership on the explicit button tap. Only this worker recycles it. */
    private fun exportExplicitly(bitmap: Bitmap, token: Long) {
        if (isDestroyed || ioExecutor.isShutdown || !launchGate.tryCommitLaunch(token)) {
            recycleBitmap(bitmap)
            return
        }
        try {
            ioExecutor.execute {
                val candidates = try {
                    prepareExternal(bitmap, token)
                } catch (_: Exception) {
                    emptyList()
                } finally {
                    recycleBitmap(bitmap)
                }
                mainHandler.post {
                    if (!isDestroyed && launchGate.isTokenCurrent(token)) {
                        if (candidates.isEmpty()) showSelectionError()
                        else {
                            LensLauncher.launchCandidateIntents(context, candidates)
                            windUp()
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            recycleBitmap(bitmap)
            if (!isDestroyed && launchGate.isTokenCurrent(token)) showSelectionError()
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        stageTimings.reset()
        launchGate.beginSession()
        // Never block main thread with disk I/O during overlay launch
    }

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        val structure = state.assistStructure ?: return
        if (isDestroyed || ioExecutor.isShutdown) return
        val token = launchGate.acquireToken()
        val w = overlayView?.width?.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val h = overlayView?.height?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        ioExecutor.execute {
            if (isDestroyed || !launchGate.isTokenCurrent(token)) return@execute
            val candidates = TapObjectDetector.extractCandidates(structure, w, h)
            mainHandler.post {
                if (!isDestroyed && launchGate.isTokenCurrent(token)) {
                    overlayView?.setAssistCandidates(candidates)
                }
            }
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        super.onHandleScreenshot(screenshot)
        if (screenshot == null) {
            Toast.makeText(context, R.string.error_secure_screen, Toast.LENGTH_SHORT).show()
            windUp()
            return
        }
        overlayView?.setScreenshot(screenshot)
    }

    override fun onBackPressed() {
        windUpAnimated()
    }

    override fun onHide() {
        super.onHide()
        launchGate.cancelActive()
        mainHandler.removeCallbacksAndMessages(null)
        overlayView?.clear()
    }

    override fun onDestroy() {
        isDestroyed = true
        launchGate.cancelActive()
        mainHandler.removeCallbacksAndMessages(null)
        overlayView?.clear()
        overlayView = null
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun windUpAnimated() {
        launchGate.cancelActive()
        mainHandler.removeCallbacksAndMessages(null)
        val view = overlayView
        if (view != null && !isDestroyed) {
            view.animateDismiss {
                if (!isDestroyed) {
                    view.clear()
                    finish()
                }
            }
        } else {
            finish()
        }
    }

    private fun windUp() {
        launchGate.cancelActive()
        mainHandler.removeCallbacksAndMessages(null)
        overlayView?.clear()
        finish()
    }

    /**
     * Lightweight, zero-allocation stage timer for profiling trigger -> selection -> crop -> sheet -> export.
     */
    internal class StageTimings {
        @Volatile var overlayShownNs: Long = 0L
        @Volatile var selectionCompleteNs: Long = 0L
        @Volatile var cropReadyNs: Long = 0L
        @Volatile var sheetVisibleNs: Long = 0L
        @Volatile var exportReadyNs: Long = 0L

        fun reset(nowNs: Long = System.nanoTime()) {
            overlayShownNs = nowNs
            selectionCompleteNs = 0L
            cropReadyNs = 0L
            sheetVisibleNs = 0L
            exportReadyNs = 0L
        }

        fun cropLatencyMs(): Double =
            if (cropReadyNs > selectionCompleteNs && selectionCompleteNs > 0L)
                (cropReadyNs - selectionCompleteNs) / 1_000_000.0
            else 0.0

        fun sheetLatencyMs(): Double =
            if (sheetVisibleNs > selectionCompleteNs && selectionCompleteNs > 0L)
                (sheetVisibleNs - selectionCompleteNs) / 1_000_000.0
            else 0.0
    }

    companion object {
        /**
         * Pure JVM-testable crop bounds calculator.
         * Returns IntArray(left, top, width, height) in bitmap pixel coordinates,
         * or null if inputs are invalid (NaN, non-positive dimensions, or <= 4px crop).
         */
        internal fun computeCropBounds(
            rectLeft: Float,
            rectTop: Float,
            rectRight: Float,
            rectBottom: Float,
            viewW: Int,
            viewH: Int,
            bmpW: Int,
            bmpH: Int
        ): IntArray? {
            if (viewW <= 0 || viewH <= 0 || bmpW <= 0 || bmpH <= 0) return null
            if (rectLeft.isNaN() || rectTop.isNaN() || rectRight.isNaN() || rectBottom.isNaN()) return null

            val normL = min(rectLeft, rectRight)
            val normR = max(rectLeft, rectRight)
            val normT = min(rectTop, rectBottom)
            val normB = max(rectTop, rectBottom)

            val scaleX = bmpW.toFloat() / viewW.toFloat()
            val scaleY = bmpH.toFloat() / viewH.toFloat()

            val left = (normL * scaleX).toInt().coerceIn(0, bmpW)
            val top = (normT * scaleY).toInt().coerceIn(0, bmpH)
            val right = (normR * scaleX).toInt().coerceIn(0, bmpW)
            val bottom = (normB * scaleY).toInt().coerceIn(0, bmpH)

            val cropW = right - left
            val cropH = bottom - top
            if (cropW <= 4 || cropH <= 4) return null
            return intArrayOf(left, top, cropW, cropH)
        }
    }
}
