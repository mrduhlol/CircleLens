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

    override fun onCreateContentView(): View {
        val view = CircleOverlayContainer(
            context = context,
            onSelectionReady = { request ->
                if (isDestroyed || ioExecutor.isShutdown) return@CircleOverlayContainer
                ioExecutor.execute {
                    val candidates = processSelectionOffThread(request)
                    mainHandler.post {
                        if (isDestroyed) return@post
                        if (candidates.isNotEmpty()) {
                            LensLauncher.launchCandidateIntents(context, candidates)
                        } else {
                            Toast.makeText(
                                context,
                                "Could not capture selection — try circling a larger area.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        windUp()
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

    private fun processSelectionOffThread(req: SelectionRequest): List<android.content.Intent> {
        val rawBmp = req.screenshot
        if (rawBmp.isRecycled || req.viewWidth <= 0 || req.viewHeight <= 0) return emptyList()

        val isHardware = rawBmp.config == Bitmap.Config.HARDWARE
        val softwareBmp = if (isHardware) {
            rawBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return emptyList()
        } else {
            rawBmp
        }

        var cropped: Bitmap? = null
        return try {
            val rect: RectF = req.rect ?: TapObjectDetector.detectAt(
                tapX = req.tapX,
                tapY = req.tapY,
                viewW = req.viewWidth,
                viewH = req.viewHeight,
                bitmap = softwareBmp,
                candidates = emptyList()
            ) ?: return emptyList()

            val scaleX = softwareBmp.width.toFloat() / req.viewWidth.toFloat()
            val scaleY = softwareBmp.height.toFloat() / req.viewHeight.toFloat()

            val left = max(0, (rect.left * scaleX).toInt())
            val top = max(0, (rect.top * scaleY).toInt())
            val right = min(softwareBmp.width, (rect.right * scaleX).toInt())
            val bottom = min(softwareBmp.height, (rect.bottom * scaleY).toInt())

            val cropW = right - left
            val cropH = bottom - top
            if (cropW <= 4 || cropH <= 4) return emptyList()

            cropped = Bitmap.createBitmap(softwareBmp, left, top, cropW, cropH)
            val uri = LensLauncher.writeTempCrop(context, cropped) ?: return emptyList()
            LensLauncher.resolveCandidateIntents(context, uri)
        } catch (_: Exception) {
            emptyList()
        } finally {
            cropped?.let { if (!it.isRecycled) it.recycle() }
            if (isHardware && !softwareBmp.isRecycled) softwareBmp.recycle()
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Never block main thread with disk I/O during overlay launch
    }

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        overlayView?.setAssistStructure(state.assistStructure)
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
        overlayView?.clear()
    }

    override fun onDestroy() {
        isDestroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun windUp() {
        overlayView?.clear()
        finish()
    }
}
