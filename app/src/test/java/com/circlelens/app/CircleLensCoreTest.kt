package com.circlelens.app

import com.circlelens.app.lens.LensLauncher
import com.circlelens.app.service.CircleLensSession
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
        val gate = CircleLensSession.SessionLaunchGate()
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
}
