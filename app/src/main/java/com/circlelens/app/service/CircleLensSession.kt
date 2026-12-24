package com.circlelens.app.service

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.circlelens.app.lens.LensLauncher
import com.circlelens.app.ui.CircleOverlayView
import com.circlelens.app.ui.LensBottomSheetView

/**
 * Hosts the instant full-screen overlay + slide-up/slide-down Lens bottom sheet.
 * Receives the screen Bitmap directly in RAM via onHandleScreenshot() — zero gallery saves.
 */
class CircleLensSession(context: Context) : VoiceInteractionSession(context) {

    private var overlayView: CircleOverlayView? = null
    private var bottomSheetView: LensBottomSheetView? = null
    private var lastCroppedBitmap: Bitmap? = null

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
        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val sheet = LensBottomSheetView(
            context = context,
            onDismissed = { windUp() },
            onOpenExternal = { launchExternalLens() }
        )

        val overlay = CircleOverlayView(
            context = context,
            onCropReady = { cropped ->
                recycleLastCrop()
                lastCroppedBitmap = cropped
                sheet.showAndSearch(
                    croppedBitmap = cropped,
                    onFallbackExternal = { launchExternalLens() }
                )
            },
            onDismiss = { windUp() }
        )

        overlayView = overlay
        bottomSheetView = sheet

        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        return root
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        LensLauncher.clearCache(context)
        bottomSheetView?.resetImmediate()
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
        val sheet = bottomSheetView
        if (sheet != null && sheet.handleBack()) {
            return
        }
        windUp()
    }

    override fun onHide() {
        super.onHide()
        cleanupBitmaps()
    }

    private fun launchExternalLens() {
        val bmp = lastCroppedBitmap
        if (bmp != null && !bmp.isRecycled) {
            LensLauncher.launch(context, bmp)
        }
        windUp()
    }

    private fun recycleLastCrop() {
        lastCroppedBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        lastCroppedBitmap = null
    }

    private fun cleanupBitmaps() {
        overlayView?.clear()
        bottomSheetView?.resetImmediate()
        recycleLastCrop()
    }

    private fun windUp() {
        cleanupBitmaps()
        finish()
    }
}
