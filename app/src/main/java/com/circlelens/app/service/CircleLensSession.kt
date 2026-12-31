package com.circlelens.app.service

import android.content.Context
import android.graphics.Bitmap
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
        }
    }

    private data class CropResult(
        val previewBitmap: Bitmap?,
        val candidates: List<android.content.Intent>
    )

    override fun onCreateContentView(): View {
        val view = CircleOverlayContainer(
            context = context,
            onSelectionReady = { request ->
                if (isDestroyed || ioExecutor.isShutdown) return@CircleOverlayContainer
                val token = launchGate.acquireToken()
                val inPlacePreview = LensLauncher.isInPlacePreviewEnabled(context)
                ioExecutor.execute {
                    if (isDestroyed || !launchGate.isTokenCurrent(token)) return@execute
                    val result = processSelectionOffThread(request, token, keepPreviewBitmap = inPlacePreview)
                    if (isDestroyed || !launchGate.isTokenCurrent(token)) {
                        result.previewBitmap?.let { if (!it.isRecycled) it.recycle() }
                        return@execute
                    }
                    mainHandler.post {
                        if (isDestroyed || !launchGate.isTokenCurrent(token)) {
                            result.previewBitmap?.let { if (!it.isRecycled) it.recycle() }
                            return@post
                        }
                        if (result.candidates.isEmpty()) {
                            result.previewBitmap?.let { if (!it.isRecycled) it.recycle() }
                            Toast.makeText(
                                context,
                                "Could not capture selection — try circling a larger area.",
                                Toast.LENGTH_SHORT
                            ).show()
                            windUp()
                            return@post
                        }

                        if (inPlacePreview && result.previewBitmap != null && !result.previewBitmap.isRecycled) {
                            // Default: show lightweight local crop preview sheet IN PLACE (zero external launch)
                            overlayView?.showPreviewSheet(
                                cropped = result.previewBitmap,
                                onOpenInLens = {
                                    if (!isDestroyed && launchGate.tryCommitLaunch(token)) {
                                        LensLauncher.launchCandidateIntents(context, result.candidates)
                                        windUp()
                                    }
                                },
                                onRecircle = {
                                    launchGate.beginSession()
                                }
                            )
                        } else {
                            // Optional Instant Google Lens mode
                            result.previewBitmap?.let { if (!it.isRecycled) it.recycle() }
                            if (launchGate.tryCommitLaunch(token)) {
                                LensLauncher.launchCandidateIntents(context, result.candidates)
                                windUp()
                            }
                        }
                    }
                }
            },
            onDismiss = {
                windUp()
            }
        )
        overlayView = view
        return view
    }

    private fun processSelectionOffThread(
        req: SelectionRequest,
        token: Long,
        keepPreviewBitmap: Boolean
    ): CropResult {
        val rawBmp = req.screenshot
        if (rawBmp.isRecycled || req.viewWidth <= 0 || req.viewHeight <= 0) {
            return CropResult(null, emptyList())
        }
        if (!launchGate.isTokenCurrent(token)) return CropResult(null, emptyList())

        val isHardware = rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return CropResult(null, emptyList())
        } else {
            rawBmp
        }

        var cropped: Bitmap? = null
        var ownedPreview: Bitmap? = null
        return try {
            if (!launchGate.isTokenCurrent(token)) return CropResult(null, emptyList())
            val rect: RectF = req.rect ?: TapObjectDetector.detectAt(
                tapX = req.tapX,
                tapY = req.tapY,
                viewW = req.viewWidth,
                viewH = req.viewHeight,
                bitmap = softwareBmp,
                candidates = emptyList()
            ) ?: return CropResult(null, emptyList())

            val bounds = computeCropBounds(
                rectLeft = rect.left,
                rectTop = rect.top,
                rectRight = rect.right,
                rectBottom = rect.bottom,
                viewW = req.viewWidth,
                viewH = req.viewHeight,
                bmpW = softwareBmp.width,
                bmpH = softwareBmp.height
            ) ?: return CropResult(null, emptyList())

            if (!launchGate.isTokenCurrent(token)) return CropResult(null, emptyList())
            cropped = Bitmap.createBitmap(softwareBmp, bounds[0], bounds[1], bounds[2], bounds[3])
            val uri = LensLauncher.writeTempCrop(context, cropped) ?: return CropResult(null, emptyList())
            if (!launchGate.isTokenCurrent(token)) return CropResult(null, emptyList())
            val candidates = LensLauncher.resolveCandidateIntents(context, uri)
            if (keepPreviewBitmap && candidates.isNotEmpty()) {
                // Ensure preview bitmap is an independent copy so recycling never touches rawBmp
                ownedPreview = if (cropped === rawBmp || cropped === softwareBmp) {
                    cropped.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    cropped.also { cropped = null }
                }
            }
            CropResult(ownedPreview, candidates)
        } catch (_: Exception) {
            ownedPreview?.let { if (!it.isRecycled) it.recycle() }
            CropResult(null, emptyList())
        } finally {
            if (cropped != null && cropped !== rawBmp && cropped !== softwareBmp && !cropped!!.isRecycled) {
                cropped!!.recycle()
            }
            if (isHardware && !softwareBmp.isRecycled) softwareBmp.recycle()
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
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
        windUp()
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
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun windUp() {
        launchGate.cancelActive()
        mainHandler.removeCallbacksAndMessages(null)
        overlayView?.clear()
        finish()
    }

    /**
     * Thread-safe generation gate preventing stale launches after dismiss/hide/re-show
     * and preventing duplicate launches within the same session generation.
     */
    internal class SessionLaunchGate {
        private val generation = AtomicLong(0L)
        private val launched = AtomicBoolean(false)

        fun beginSession(): Long {
            launched.set(false)
            return generation.incrementAndGet()
        }

        fun acquireToken(): Long = generation.get()

        fun isTokenCurrent(token: Long): Boolean = generation.get() == token

        fun tryCommitLaunch(token: Long): Boolean {
            if (generation.get() != token) return false
            return launched.compareAndSet(false, true) && generation.get() == token
        }

        fun cancelActive() {
            generation.incrementAndGet()
            launched.set(false)
        }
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
