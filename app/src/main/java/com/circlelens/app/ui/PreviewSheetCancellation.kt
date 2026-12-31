package com.circlelens.app.ui

/**
 * Invalidates pending external work at the moment the user commits to recircle or
 * dismiss. The view can then clear its callbacks or run its exit animation safely.
 */
internal class PreviewSheetCancellation(private val invalidateSelection: () -> Unit) {
    fun recircle(resetUi: () -> Unit) {
        invalidateSelection()
        resetUi()
    }

    fun finishSwipe(
        released: Boolean,
        dragDyPx: Float,
        sheetHeightPx: Float,
        minDismissPx: Float
    ): Boolean {
        if (!released || !shouldDismiss(dragDyPx, sheetHeightPx, minDismissPx)) return false
        invalidateSelection()
        return true
    }

    companion object {
        fun shouldDismiss(dragDyPx: Float, sheetHeightPx: Float, minDismissPx: Float): Boolean {
            if (dragDyPx <= 0f) return false
            val proportional = if (sheetHeightPx > 0f) sheetHeightPx * 0.25f else minDismissPx
            return dragDyPx >= minOf(minDismissPx, proportional)
        }
    }
}
