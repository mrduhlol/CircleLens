package com.circlelens.app.service

import android.content.Context
import android.graphics.Bitmap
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
import java.util.concurrent.Executors

/**
 * Hosts the instant full-screen overlay when the user long-presses the power button.
 * Compresses the cropped RAM Bitmap off the main thread, hands off to native Google Lens,
 * and calls finish() so the notification panel is never blocked and Back returns to the prior app.
 */
class CircleLensSession(context: Context) : VoiceInteractionSession(context) {

    private var overlayView: CircleOverlayContainer? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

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
            onCropReady = { cropped ->
                val startMs = android.os.SystemClock.elapsedRealtime()
                ioExecutor.execute {
                    val uri = try {
                        LensLauncher.writeTempCrop(context, cropped)
                    } finally {
                        if (!cropped.isRecycled) cropped.recycle()
                    }
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startMs
                    val delay = (60L - elapsed).coerceAtLeast(0L)
                    mainHandler.postDelayed({
                        if (uri != null) {
                            LensLauncher.launchUri(context, uri) { intent, opts ->
                                try {
                                    // Launch in the assistant stack on top of the current app
                                    // to avoid recents/app-switch transitions on dismiss.
                                    startAssistantActivity(intent, opts ?: Bundle.EMPTY)
                                } catch (_: Exception) {
                                    context.startActivity(intent, opts)
                                }
                            }
                        }
                        windUp()
                    }, delay)
                }
            },
            onDismiss = {
                windUp()
            }
        )
        overlayView = view
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        LensLauncher.clearCache(context)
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
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun windUp() {
        overlayView?.clear()
        finish()
    }
}
