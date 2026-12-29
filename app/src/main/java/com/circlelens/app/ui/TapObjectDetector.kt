package com.circlelens.app.ui

import android.app.assist.AssistStructure
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fast, zero-dependency Tap-to-Select detector:
 * 1. Uses Android's AssistStructure view hierarchy to find exact ImageView / media card bounds.
 * 2. Falls back to a lightweight downscaled-bitmap border scan for WebViews, browsers, or games.
 */
object TapObjectDetector {

    data class Candidate(
        val rect: RectF,
        val isImageLike: Boolean
    )

    fun extractCandidates(structure: AssistStructure?, screenW: Int, screenH: Int): List<Candidate> {
        if (structure == null || screenW <= 0 || screenH <= 0) return emptyList()
        val results = mutableListOf<Candidate>()
        val screenArea = screenW.toFloat() * screenH.toFloat()

        for (i in 0 until structure.windowNodeCount) {
            val windowNode = structure.getWindowNodeAt(i)
            val root = windowNode.rootViewNode ?: continue
            traverse(
                node = root,
                parentLeft = windowNode.left,
                parentTop = windowNode.top,
                screenW = screenW,
                screenH = screenH,
                screenArea = screenArea,
                out = results
            )
        }
        return results
    }

    private fun traverse(
        node: AssistStructure.ViewNode,
        parentLeft: Int,
        parentTop: Int,
        screenW: Int,
        screenH: Int,
        screenArea: Float,
        out: MutableList<Candidate>
    ) {
        if (node.visibility != android.view.View.VISIBLE) return

        val left = parentLeft + node.left
        val top = parentTop + node.top
        val right = left + node.width
        val bottom = top + node.height

        val clampedL = left.coerceIn(0, screenW).toFloat()
        val clampedT = top.coerceIn(0, screenH).toFloat()
        val clampedR = right.coerceIn(0, screenW).toFloat()
        val clampedB = bottom.coerceIn(0, screenH).toFloat()

        val w = clampedR - clampedL
        val h = clampedB - clampedT
        val area = w * h

        val className = node.className.orEmpty()
        val isImageLike = className.contains("Image", ignoreCase = true) ||
            className.contains("Photo", ignoreCase = true) ||
            className.contains("Media", ignoreCase = true) ||
            className.contains("Video", ignoreCase = true) ||
            className.contains("Surface", ignoreCase = true) ||
            className.contains("Texture", ignoreCase = true) ||
            className.contains("Drawee", ignoreCase = true)

        // Keep nodes that are meaningful in size (not tiny icons and not the entire screen wrapper)
        val minSide = min(screenW, screenH) * 0.08f
        if (w >= minSide && h >= minSide && area < screenArea * 0.92f) {
            if (isImageLike || node.childCount == 0) {
                out.add(Candidate(RectF(clampedL, clampedT, clampedR, clampedB), isImageLike))
            }
        }

        val childOffsetX = left - node.scrollX
        val childOffsetY = top - node.scrollY
        for (i in 0 until node.childCount) {
            val child = node.getChildAt(i) ?: continue
            traverse(child, childOffsetX, childOffsetY, screenW, screenH, screenArea, out)
        }
    }

    /**
     * Fast UI-thread lookup against AssistStructure candidates only (zero bitmap access).
     */
    fun findCandidateAt(tapX: Float, tapY: Float, candidates: List<Candidate>): RectF? {
        var bestImageRect: RectF? = null
        var bestImageArea = Float.MAX_VALUE
        var bestLeafRect: RectF? = null
        var bestLeafArea = Float.MAX_VALUE

        for (i in 0 until candidates.size) {
            val c = candidates[i]
            val r = c.rect
            if (!r.contains(tapX, tapY)) continue
            val area = r.width() * r.height()
            if (c.isImageLike) {
                if (area < bestImageArea) {
                    bestImageArea = area
                    bestImageRect = r
                }
            } else if (area < bestLeafArea) {
                bestLeafArea = area
                bestLeafRect = r
            }
        }
        return (bestImageRect ?: bestLeafRect)?.let { RectF(it) }
    }

    /**
     * Detects the best bounding box (in view coordinates) for a tap at (tapX, tapY).
     * Zero intermediate list allocations on the hot path.
     */
    fun detectAt(
        tapX: Float,
        tapY: Float,
        viewW: Int,
        viewH: Int,
        bitmap: Bitmap?,
        candidates: List<Candidate>
    ): RectF? {
        if (viewW <= 0 || viewH <= 0) return null

        findCandidateAt(tapX, tapY, candidates)?.let { return it }

        // 2. Fallback: fast downscaled bitmap border scan around the tap point
        if (bitmap != null && !bitmap.isRecycled) {
            val detected = detectFromBitmap(tapX, tapY, viewW, viewH, bitmap)
            if (detected != null) return detected
        }

        // 3. Last resort: clean square region centered on the tap
        val half = min(viewW, viewH) * 0.22f
        return RectF(
            max(0f, tapX - half),
            max(0f, tapY - half),
            min(viewW.toFloat(), tapX + half),
            min(viewH.toFloat(), tapY + half)
        )
    }

    /**
     * Scans outward from (tapX, tapY) on a downscaled copy of the screenshot to find
     * uniform background/gutter rows and columns framing an embedded image.
     */
    private fun detectFromBitmap(
        tapX: Float,
        tapY: Float,
        viewW: Int,
        viewH: Int,
        bitmap: Bitmap
    ): RectF? {
        val targetW = 180
        val scale = targetW.toFloat() / bitmap.width.toFloat()
        val targetH = max(1, (bitmap.height * scale).toInt())

        val small = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        return try {
            val sx = ((tapX / viewW) * targetW).toInt().coerceIn(0, targetW - 1)
            val sy = ((tapY / viewH) * targetH).toInt().coerceIn(0, targetH - 1)

            val pixels = IntArray(targetW * targetH)
            small.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)

            val norm = detectBoundsFromPixels(pixels, targetW, targetH, sx, sy) ?: return null
            RectF(
                norm[0] * viewW,
                norm[1] * viewH,
                norm[2] * viewW,
                norm[3] * viewH
            )
        } finally {
            if (small !== bitmap && !small.isRecycled) small.recycle()
        }
    }

    /**
     * Pure JVM-testable pixel-array border detector.
     * Returns normalized [left, top, right, bottom] in 0f..1f, or null if no image region found.
     */
    internal fun detectBoundsFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        sx: Int,
        sy: Int
    ): FloatArray? {
        if (width <= 2 || height <= 2 || pixels.size < width * height) return null

        val bandHalfW = max(8, width / 10)
        val xStart = (sx - bandHalfW).coerceAtLeast(0)
        val xEnd = (sx + bandHalfW).coerceAtMost(width - 1)

        var top = sy.coerceIn(0, height - 1)
        while (top > 1 && !isUniformHorizontalBand(pixels, width, top, xStart, xEnd)) {
            top--
        }
        var bottom = sy.coerceIn(0, height - 1)
        while (bottom < height - 2 && !isUniformHorizontalBand(pixels, width, bottom, xStart, xEnd)) {
            bottom++
        }

        val yStart = max(0, top + 2)
        val yEnd = min(height - 1, bottom - 2)
        var left = sx.coerceIn(0, width - 1)
        var right = left
        if (yEnd > yStart + 4) {
            while (left > 1 && !isUniformVerticalBand(pixels, width, left, yStart, yEnd)) {
                left--
            }
            while (right < width - 2 && !isUniformVerticalBand(pixels, width, right, yStart, yEnd)) {
                right++
            }
        } else {
            left = max(0, sx - width / 3)
            right = min(width - 1, sx + width / 3)
        }

        val boxW = right - left
        val boxH = bottom - top
        if (boxW < width * 0.12f || boxH < height * 0.08f) {
            return null
        }

        return floatArrayOf(
            left.toFloat() / width,
            top.toFloat() / height,
            right.toFloat() / width,
            bottom.toFloat() / height
        )
    }

    private fun isUniformHorizontalBand(
        pixels: IntArray,
        stride: Int,
        y: Int,
        xStart: Int,
        xEnd: Int
    ): Boolean {
        val rowOffset = y * stride
        val ref = pixels[rowOffset + xStart]
        val r0 = (ref shr 16) and 0xFF
        val g0 = (ref shr 8) and 0xFF
        val b0 = ref and 0xFF
        for (x in xStart..xEnd) {
            val c = pixels[rowOffset + x]
            val diff = abs(((c shr 16) and 0xFF) - r0) +
                abs(((c shr 8) and 0xFF) - g0) +
                abs((c and 0xFF) - b0)
            if (diff > 24) return false
        }
        return true
    }

    private fun isUniformVerticalBand(
        pixels: IntArray,
        stride: Int,
        x: Int,
        yStart: Int,
        yEnd: Int
    ): Boolean {
        val ref = pixels[yStart * stride + x]
        val r0 = (ref shr 16) and 0xFF
        val g0 = (ref shr 8) and 0xFF
        val b0 = ref and 0xFF
        for (y in yStart..yEnd) {
            val c = pixels[y * stride + x]
            val diff = abs(((c shr 16) and 0xFF) - r0) +
                abs(((c shr 8) and 0xFF) - g0) +
                abs((c and 0xFF) - b0)
            if (diff > 24) return false
        }
        return true
    }
}
