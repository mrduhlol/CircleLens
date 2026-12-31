package com.circlelens.app.service

import org.junit.Assert.*
import org.junit.Test

class PreviewExportTest {
    @Test fun previewDoesNotEncodeOrResolveExternalTargets() {
        var previews = 0
        var exports = 0
        val result = routeSelection(true,
            createPreview = { ++previews; "local bitmap" },
            prepareExternal = { ++exports; listOf("external intent") })
        assertEquals("local bitmap", result.preview)
        assertTrue(result.candidates.isEmpty())
        assertEquals(1, previews)
        assertEquals(0, exports)
    }

    @Test fun previewFailureNeverFallsThroughToExternalSearch() {
        var exports = 0
        val result = routeSelection<String, String>(true, { null }, { ++exports; listOf("intent") })
        assertNull(result.preview)
        assertTrue(result.candidates.isEmpty())
        assertEquals(0, exports)
    }

    @Test fun instantModePreparesExternalOnly() {
        val result = routeSelection<String, String>(false,
            createPreview = { error("instant mode must not create a preview") },
            prepareExternal = { listOf("primary", "fallback") })
        assertNull(result.preview)
        assertEquals(listOf("primary", "fallback"), result.candidates)
    }

    @Test fun openTransfersOwnershipExactlyOnceAndDismissDoesNotRecycleWorkerBitmap() {
        val ownership = PreviewOwnership<String>()
        val disposed = mutableListOf<String>()
        ownership.replace("crop", disposed::add)
        val worker = ownership.take()
        assertEquals("crop", worker)
        assertNull(ownership.take())
        ownership.discard(disposed::add)
        assertTrue(disposed.isEmpty())
        // Worker finally disposes after export or cancellation, not the cleared sheet.
        disposed.add(worker!!)
        assertEquals(listOf("crop"), disposed)
    }

    @Test fun recircleDiscardsUnopenedPreviewAndReplacementDisposesPriorCrop() {
        val ownership = PreviewOwnership<String>()
        val disposed = mutableListOf<String>()
        ownership.replace("first", disposed::add)
        ownership.replace("second", disposed::add)
        ownership.discard(disposed::add)
        ownership.discard(disposed::add)
        assertEquals(listOf("first", "second"), disposed)
        assertNull(ownership.take())
    }
}
