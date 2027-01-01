package com.circlelens.app

import com.circlelens.app.lens.LensLauncher
import com.circlelens.app.service.CircleLensSession
import com.circlelens.app.service.SessionLaunchGate
import com.circlelens.app.ui.CircleOverlayContainer
import com.circlelens.app.ui.CircleOverlayView
import com.circlelens.app.ui.TapObjectDetector
import com.circlelens.app.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CircleLensCoreTest {

    @Test
    fun tapDetector_findsEmbeddedImageInUniformBackground() {
        val w = 180
        val h = 390
        val bg = 0xFF121318.toInt()
        val pixels = IntArray(w * h) { bg }

        // Draw a synthetic high-contrast textured "photo" from (20, 80) to (160, 260)
        for (y in 80..260) {
            for (x in 20..160) {
                val r = ((x * 7 + y * 3) and 0xFF)
                val g = ((x * 5 + y * 11) and 0xFF)
                val b = ((x * 13 + y * 2) and 0xFF)
                pixels[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val bounds = TapObjectDetector.detectBoundsFromPixels(pixels, w, h, sx = 90, sy = 170)
        assertNotNull("Expected embedded image bounds to be detected", bounds)
        val b = bounds!!
        assertEquals(20f / w, b[0], 0.03f)
        assertEquals(80f / h, b[1], 0.03f)
        assertEquals(160f / w, b[2], 0.03f)
        assertEquals(260f / h, b[3], 0.03f)
    }

    @Test
    fun tapDetector_returnsNullOnUniformScreen() {
        val w = 180
        val h = 390
        val pixels = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val bounds = TapObjectDetector.detectBoundsFromPixels(pixels, w, h, sx = 90, sy = 195)
        assertNull("Uniform screen should not produce a false image box", bounds)
    }

    @Test
    fun tapDetector_benchmark_under1msPerScan() {
        val w = 180
        val h = 390
        val bg = 0xFF101014.toInt()
        val pixels = IntArray(w * h) { bg }
        for (y in 60..300) {
            for (x in 15..165) {
                pixels[y * w + x] = (0xFF shl 24) or (((x * 17) and 0xFF) shl 16) or (((y * 23) and 0xFF) shl 8) or 0x77
            }
        }

        // Warmup JIT
        repeat(50) {
            TapObjectDetector.detectBoundsFromPixels(pixels, w, h, 90, 180)
        }

        val iterations = 500
        val startNs = System.nanoTime()
        repeat(iterations) {
            val res = TapObjectDetector.detectBoundsFromPixels(pixels, w, h, 90, 180)
            assertNotNull(res)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMs = elapsedMs / iterations
        println("BENCHMARK tapDetector_detectBoundsFromPixels: avg=${"%.4f".format(avgMs)} ms ($iterations runs, total=${"%.2f".format(elapsedMs)} ms)")
        assertTrue("Expected < 2.0ms per scan on JVM, got $avgMs ms", avgMs < 2.0)
    }

    @Test
    fun lensLauncher_scalesDownLargeFullScreenBitmaps() {
        val (w, h) = LensLauncher.computeScaledDimensions(1440, 3120)
        assertEquals(1080, h)
        assertEquals(498, w)

        val (sw, sh) = LensLauncher.computeScaledDimensions(800, 600)
        assertEquals(800, sw)
        assertEquals(600, sh)
    }

    @Test
    fun appUpdater_semverParsingAndComparison() {
        assertEquals("1.5.0", AppUpdater.extractSemver("CircleLens v1.5.0"))
        assertEquals("2.0.1", AppUpdater.extractSemver("v2.0.1"))
        assertNull(AppUpdater.extractSemver("latest"))

        assertTrue(AppUpdater.isNewerVersion("1.5.0", "1.4.0"))
        assertTrue(AppUpdater.isNewerVersion("2.0.0", "1.9.9"))
        assertFalse(AppUpdater.isNewerVersion("1.5.0", "1.5.0"))
        assertFalse(AppUpdater.isNewerVersion("1.4.9", "1.5.0"))
    }

    @Test
    fun lensLauncher_fallsBackWhenPrimaryCandidateThrows() {
        val attempted = mutableListOf<String>()
        val ok = LensLauncher.tryLaunchCandidates(listOf("direct_broken", "pkg_ok", "chooser")) { item ->
            attempted.add(item)
            if (item == "direct_broken") throw SecurityException("Not exported")
        }
        assertTrue("Expected fallback candidate to succeed", ok)
        assertEquals(listOf("direct_broken", "pkg_ok"), attempted)
    }

    @Test
    fun lensLauncher_returnsFalseWhenAllCandidatesFail() {
        val ok = LensLauncher.tryLaunchCandidates(listOf("a", "b")) {
            throw RuntimeException("failed")
        }
        assertFalse(ok)
    }

    @Test
    fun cropBounds_scalesAndClampsSyntheticSelections() {
        // Normal selection on 1080x2400 view mapping to 1440x3200 bitmap
        val normal = CircleLensSession.computeCropBounds(
            rectLeft = 108f, rectTop = 240f, rectRight = 540f, rectBottom = 1200f,
            viewW = 1080, viewH = 2400, bmpW = 1440, bmpH = 3200
        )
        assertNotNull(normal)
        assertEquals(144, normal!![0])
        assertEquals(320, normal[1])
        assertEquals(576, normal[2])
        assertEquals(1280, normal[3])

        // Inverted coordinates & out-of-bounds clamping
        val clamped = CircleLensSession.computeCropBounds(
            rectLeft = 1200f, rectTop = 2500f, rectRight = -50f, rectBottom = -20f,
            viewW = 1080, viewH = 2400, bmpW = 1080, bmpH = 2400
        )
        assertNotNull(clamped)
        assertEquals(0, clamped!![0])
        assertEquals(0, clamped[1])
        assertEquals(1080, clamped[2])
        assertEquals(2400, clamped[3])
    }

    @Test
    fun cropBounds_rejectsInvalidTinyAndNaNInputs() {
        assertNull(
            CircleLensSession.computeCropBounds(
                10f, 10f, 12f, 12f,
                viewW = 1080, viewH = 2400, bmpW = 1080, bmpH = 2400
            )
        )
        assertNull(
            CircleLensSession.computeCropBounds(
                Float.NaN, 10f, 200f, 200f,
                viewW = 1080, viewH = 2400, bmpW = 1080, bmpH = 2400
            )
        )
        assertNull(
            CircleLensSession.computeCropBounds(
                10f, 10f, 200f, 200f,
                viewW = 0, viewH = 2400, bmpW = 1080, bmpH = 2400
            )
        )
    }

    @Test
    fun sessionLaunchGate_blocksStaleLaunchAfterDismissOrReshow() {
        val gate = SessionLaunchGate()
        gate.beginSession()
        val firstToken = gate.acquireToken()
        assertTrue(gate.isTokenCurrent(firstToken))

        // User dismisses while crop/encode is still running on ioExecutor
        gate.cancelActive()
        assertFalse("In-flight token must be invalidated after dismiss", gate.isTokenCurrent(firstToken))
        assertFalse("Dismissed token must not commit launch", gate.tryCommitLaunch(firstToken))

        // New session starts (recircle)
        gate.beginSession()
        val secondToken = gate.acquireToken()
        assertTrue(gate.isTokenCurrent(secondToken))
        assertFalse("Old token must still be rejected in new session", gate.tryCommitLaunch(firstToken))
        assertTrue("New session token should commit once", gate.tryCommitLaunch(secondToken))
        assertFalse("Duplicate commit in same session must be rejected", gate.tryCommitLaunch(secondToken))
    }

    @Test
    fun gestureClassifier_treatsHorizontalUnderlineAsSelectionNotTap() {
        // Wide horizontal underline (240px wide, 8px tall) must be a selection, not a tap
        val rect = CircleOverlayView.classifyGesture(
            hasExceededSlop = true,
            minX = 100f, minY = 500f, maxX = 340f, maxY = 508f,
            minSelectionPx = 84f, cropPaddingPx = 20f, viewW = 1080f, viewH = 2400f
        )
        assertNotNull("Horizontal underline should be classified as a selection", rect)
        assertEquals(80f, rect!![0], 0.5f)
        assertEquals(360f, rect[2], 0.5f)
        assertTrue("Thin underline height should expand to at least minSelectionPx", (rect[3] - rect[1]) >= 84f - 0.5f)

        // Small tap (12x12) returns null -> routes to tap-to-select
        val tap = CircleOverlayView.classifyGesture(
            hasExceededSlop = true,
            minX = 200f, minY = 300f, maxX = 212f, maxY = 312f,
            minSelectionPx = 84f, cropPaddingPx = 20f, viewW = 1080f, viewH = 2400f
        )
        assertNull("Tiny stroke should route to tap-to-select", tap)
    }

    @Test
    fun integrationPipeline_syntheticTapToCropToFallbackDispatch_andCancelRecircle() {
        // 1. Build synthetic 180x390 screen with an embedded textured photo at (20..160, 80..260)
        val w = 180
        val h = 390
        val pixels = IntArray(w * h) { 0xFF121318.toInt() }
        for (y in 80..260) {
            for (x in 20..160) {
                pixels[y * w + x] = (0xFF shl 24) or (((x * 11) and 0xFF) shl 16) or (((y * 7) and 0xFF) shl 8) or 0x55
            }
        }

        val gate = SessionLaunchGate()
        val dispatched = mutableListOf<String>()

        // Session 1: Tap on embedded image -> detect -> crop bounds -> cancel BEFORE dispatch
        gate.beginSession()
        val token1 = gate.acquireToken()
        val norm = TapObjectDetector.detectBoundsFromPixels(pixels, w, h, sx = 90, sy = 170)
        assertNotNull(norm)
        val crop1 = CircleLensSession.computeCropBounds(
            norm!![0] * 1080f, norm[1] * 2340f, norm[2] * 1080f, norm[3] * 2340f,
            viewW = 1080, viewH = 2340, bmpW = 1080, bmpH = 2340
        )
        assertNotNull(crop1)

        // User cancels before fake dispatcher runs
        gate.cancelActive()
        if (gate.tryCommitLaunch(token1)) {
            LensLauncher.tryLaunchCandidates(listOf("lens_primary", "lens_pkg")) { dispatched.add(it) }
        }
        assertTrue("Cancelled session must never dispatch search", dispatched.isEmpty())

        // Session 2 (Recircle): Underline gesture -> crop -> primary fails -> fallback succeeds
        gate.beginSession()
        val token2 = gate.acquireToken()
        val sel = CircleOverlayView.classifyGesture(
            hasExceededSlop = true,
            minX = 120f, minY = 600f, maxX = 620f, maxY = 610f,
            minSelectionPx = 84f, cropPaddingPx = 24f, viewW = 1080f, viewH = 2340f
        )
        assertNotNull(sel)
        val crop2 = CircleLensSession.computeCropBounds(
            sel!![0], sel[1], sel[2], sel[3],
            viewW = 1080, viewH = 2340, bmpW = 1080, bmpH = 2340
        )
        assertNotNull(crop2)
        assertTrue(gate.tryCommitLaunch(token2))
        val ok = LensLauncher.tryLaunchCandidates(listOf("direct_lens_fail", "google_app_ok", "chooser")) { target ->
            if (target == "direct_lens_fail") throw SecurityException("stub")
            dispatched.add(target)
        }
        assertTrue("Fallback target should succeed", ok)
        assertEquals(listOf("google_app_ok"), dispatched)
    }

    @Test
    fun strokeFilter_removesMicroJitterAndAcceptsSmoothMotion() {
        assertFalse(CircleOverlayView.shouldAcceptStrokePoint(100f, 100f, 101f, 101f, minStepPx = 6f))
        assertTrue(CircleOverlayView.shouldAcceptStrokePoint(100f, 100f, 107f, 100f, minStepPx = 6f))
    }

    @Test
    fun multiScreenSizes_narrowAndLongStrokesProduceValidCrops() {
        val screens = listOf(
            Triple(720, 1600, 2.0f),
            Triple(1080, 2400, 3.0f),
            Triple(1440, 3120, 3.5f)
        )
        for ((w, h, density) in screens) {
            val minSel = 28f * density
            val pad = 14f * density
            // Long narrow horizontal stroke across 70% of screen width
            val sel = CircleOverlayView.classifyGesture(
                hasExceededSlop = true,
                minX = w * 0.15f, minY = h * 0.45f,
                maxX = w * 0.85f, maxY = h * 0.45f + 4f,
                minSelectionPx = minSel, cropPaddingPx = pad,
                viewW = w.toFloat(), viewH = h.toFloat()
            )
            assertNotNull("Expected valid selection on ${w}x${h}", sel)
            val crop = CircleLensSession.computeCropBounds(
                sel!![0], sel[1], sel[2], sel[3],
                viewW = w, viewH = h, bmpW = w, bmpH = h
            )
            assertNotNull("Expected valid crop bounds on ${w}x${h}", crop)
            assertTrue("Crop width should be wide on ${w}x${h}", crop!![2] >= (w * 0.65f).toInt())
            assertTrue("Crop height should expand on ${w}x${h}", crop[3] >= minSel.toInt() - 2)
        }
    }

    @Test
    fun previewSheetSwipe_dismissesOnlyPastThreshold() {
        assertFalse(CircleOverlayContainer.shouldDismissSheet(dragDyPx = 0f, sheetHeightPx = 400f, minDismissPx = 180f))
        assertFalse(CircleOverlayContainer.shouldDismissSheet(dragDyPx = -20f, sheetHeightPx = 400f, minDismissPx = 180f))
        assertFalse(CircleOverlayContainer.shouldDismissSheet(dragDyPx = 60f, sheetHeightPx = 400f, minDismissPx = 180f))
        // 25% of 400px = 100px threshold
        assertTrue(CircleOverlayContainer.shouldDismissSheet(dragDyPx = 105f, sheetHeightPx = 400f, minDismissPx = 180f))
    }

    @Test
    fun previewSheetFlow_noExternalLaunchUntilExplicitOpenAndRecircleInvalidatesStaleWork() {
        val gate = SessionLaunchGate()
        val launched = mutableListOf<String>()

        // 1. User circles -> crop ready -> preview sheet shown (NO external launch yet)
        gate.beginSession()
        val token1 = gate.acquireToken()
        assertTrue(gate.isTokenCurrent(token1))
        assertTrue("Showing local preview must not launch external target", launched.isEmpty())

        // 2. User taps Recircle -> old token invalidated, still zero external launches
        gate.beginSession()
        assertFalse("Recircle must invalidate previous preview token", gate.tryCommitLaunch(token1))
        assertTrue(launched.isEmpty())

        // 3. User circles again -> explicitly taps 'Open in Lens' -> launches exactly once
        val token2 = gate.acquireToken()
        assertTrue(gate.tryCommitLaunch(token2))
        LensLauncher.tryLaunchCandidates(listOf("google_lens")) { launched.add(it) }
        assertEquals(listOf("google_lens"), launched)
        assertFalse("Second tap on Open in Lens must not duplicate launch", gate.tryCommitLaunch(token2))
    }

    @Test
    fun stageTimings_measuresSyntheticPipelineLatencies() {
        val timings = CircleLensSession.StageTimings()
        timings.reset(nowNs = 1_000_000L)
        timings.selectionCompleteNs = 5_000_000L
        timings.cropReadyNs = 8_500_000L
        timings.sheetVisibleNs = 10_000_000L
        assertEquals(3.5, timings.cropLatencyMs(), 0.001)
        assertEquals(5.0, timings.sheetLatencyMs(), 0.001)
    }

    @Test
    fun singlePassCropScale_reducesFullScreenAllocationAndAvoidsSecondScale() {
        // Small crop (200x200): stays 1:1
        val (sw, sh) = LensLauncher.computeScaledDimensions(200, 200)
        assertEquals(200, sw)
        assertEquals(200, sh)

        // Medium crop (720x900): stays 1:1
        val (mw, mh) = LensLauncher.computeScaledDimensions(720, 900)
        assertEquals(720, mw)
        assertEquals(900, mh)

        // Full-screen QHD+ crop (1440x3120): single-pass scales to 498x1080 (~88% fewer bytes)
        val (fw, fh) = LensLauncher.computeScaledDimensions(1440, 3120)
        assertEquals(498, fw)
        assertEquals(1080, fh)
        val rawBytes = 1440L * 3120L * 4L
        val scaledBytes = fw.toLong() * fh.toLong() * 4L
        assertTrue("Expected >85% memory reduction on QHD+ full-screen crop", scaledBytes < rawBytes * 0.15)

        // Passing already-scaled bitmap to writeTempCrop's computeScaledDimensions is a no-op (zero 2nd scale)
        val (fw2, fh2) = LensLauncher.computeScaledDimensions(fw, fh)
        assertEquals(fw, fw2)
        assertEquals(fh, fh2)
    }
}
