package com.circlelens.app.service

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import com.circlelens.app.lens.LensLauncher
import com.circlelens.app.ui.CircleOverlayView

/**
 * Hosts the instant full-screen overlay when the user long-presses the power button.
 * Immediately hands off the cropped RAM Bitmap to native Google Lens and calls finish()
 * so the notification panel is never blocked and Back returns straight to the prior app.
 */
class CircleLensSession(context: Context) : VoiceInteractionSession(context) {

    private var overlayView: CircleOverlayView? = null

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
        val view = CircleOverlayView(
            context = context,
            onCropReady = { cropped ->
                LensLauncher.launch(context, cropped)
                cropped.recycle()
                windUp()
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

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        super.onHandleScreenshot(screenshot)
        if (screenshot == null) {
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

    private fun windUp() {
        overlayView?.clear()
        finish()
    }
}
