package com.brimdrop.android

import com.brimdrop.android.transfer.RecentMediaScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentMediaScannerTest {

    @Test
    fun clampPhotoLimitEnforcesOneToTwelveRange() {
        assertEquals(1, RecentMediaScanner.clampPhotoLimit(-5))
        assertEquals(1, RecentMediaScanner.clampPhotoLimit(0))
        assertEquals(6, RecentMediaScanner.clampPhotoLimit(6))
        assertEquals(12, RecentMediaScanner.clampPhotoLimit(12))
        assertEquals(12, RecentMediaScanner.clampPhotoLimit(200))
    }

    @Test
    fun computeInSampleSizeScalesLargePhotosAsPowerOfTwo() {
        // 48MP smartphone photo (8000 x 6000) targeting 160px thumbnail -> 32x downsample
        val sample48Mp = RecentMediaScanner.computeInSampleSize(8000, 6000, 160)
        assertEquals(32, sample48Mp)
        assertTrue((sample48Mp and (sample48Mp - 1)) == 0)

        // 4K photo (4032 x 3024) targeting 160px -> 16x downsample
        assertEquals(16, RecentMediaScanner.computeInSampleSize(4032, 3024, 160))

        // Small image already <= 160px -> 1x (no downsampling)
        assertEquals(1, RecentMediaScanner.computeInSampleSize(120, 90, 160))

        // Defensive bounds on zero/negative inputs
        assertEquals(1, RecentMediaScanner.computeInSampleSize(0, 0, 160))
        assertEquals(1, RecentMediaScanner.computeInSampleSize(-100, 400, 160))
        assertEquals(1, RecentMediaScanner.computeInSampleSize(400, 400, 0))
    }

    @Test
    fun extractMediaIdFromEventPrefersTitleAndFallsBackToPayloadJson() {
        assertEquals(
            "photo-1042",
            RecentMediaScanner.extractMediaIdFromEvent(
                title = "photo-1042",
                payloadJson = """{"media_id":"photo-9999"}""",
            ),
        )
        assertEquals(
            "photo-9999",
            RecentMediaScanner.extractMediaIdFromEvent(
                title = "  ",
                payloadJson = """{"media_id": "photo-9999"}""",
            ),
        )
        assertNull(RecentMediaScanner.extractMediaIdFromEvent(null, """{"other":"value"}"""))
        assertNull(RecentMediaScanner.extractMediaIdFromEvent("", null))
    }
}
