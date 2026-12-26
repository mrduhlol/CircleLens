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
     * Detects the best bounding box (in view coordinates) for a tap at (tapX, tapY).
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

        // 1. Prefer exact ImageView / media node from AssistStructure containing the tap
        val containing = candidates.filter { it.rect.contains(tapX, tapY) }
        val bestImageNode = containing
            .filter { it.isImageLike }
            .minByOrNull { it.rect.width() * it.rect.height() }
        if (bestImageNode != null) {
            return RectF(bestImageNode.rect)
        }

        val bestLeafNode = containing
            .minByOrNull { it.rect.width() * it.rect.height() }
        if (bestLeafNode != null) {
            return RectF(bestLeafNode.rect)
        }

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

            // Expand vertically until hitting a low-variance (uniform background/gutter) row
            val bandHalfW = max(8, targetW / 10)
            val xStart = (sx - bandHalfW).coerceAtLeast(0)
            val xEnd = (sx + bandHalfW).coerceAtMost(targetW - 1)

            var top = sy
            while (top > 1 && !isUniformHorizontalBand(pixels, targetW, top, xStart, xEnd)) {
                top--
            }
            var bottom = sy
            while (bottom < targetH - 2 && !isUniformHorizontalBand(pixels, targetW, bottom, xStart, xEnd)) {
                bottom++
            }

            // Expand horizontally within [top..bottom] until hitting a uniform vertical strip
            val yStart = max(0, top + 2)
            val yEnd = min(targetH - 1, bottom - 2)
            var left = sx
            var right = sx
            if (yEnd > yStart + 4) {
                while (left > 1 && !isUniformVerticalBand(pixels, targetW, left, yStart, yEnd)) {
                    left--
                }
                while (right < targetW - 2 && !isUniformVerticalBand(pixels, targetW, right, yStart, yEnd)) {
                    right++
                }
            } else {
                left = max(0, sx - targetW / 3)
                right = min(targetW - 1, sx + targetW / 3)
            }

            val boxW = right - left
            val boxH = bottom - top
            if (boxW < targetW * 0.12f || boxH < targetH * 0.08f) {
                null
            } else {
                RectF(
                    (left.toFloat() / targetW) * viewW,
                    (top.toFloat() / targetH) * viewH,
                    (right.toFloat() / targetW) * viewW,
                    (bottom.toFloat() / targetH) * viewH
                )
            }
        } finally {
            if (!small.isRecycled) small.recycle()
        }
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
        val r0 = Color.red(ref)
        val g0 = Color.green(ref)
        val b0 = Color.blue(ref)
        var maxDiff = 0
        for (x in xStart..xEnd) {
            val c = pixels[rowOffset + x]
            val diff = abs(Color.red(c) - r0) + abs(Color.green(c) - g0) + abs(Color.blue(c) - b0)
            if (diff > maxDiff) maxDiff = diff
            if (maxDiff > 24) return false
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
        val r0 = Color.red(ref)
        val g0 = Color.green(ref)
        val b0 = Color.blue(ref)
        var maxDiff = 0
        for (y in yStart..yEnd) {
            val c = pixels[y * stride + x]
            val diff = abs(Color.red(c) - r0) + abs(Color.green(c) - g0) + abs(Color.blue(c) - b0)
            if (diff > maxDiff) maxDiff = diff
            if (maxDiff > 24) return false
        }
        return true
    }
}
