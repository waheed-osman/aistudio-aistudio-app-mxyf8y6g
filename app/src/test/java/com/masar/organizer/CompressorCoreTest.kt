package com.masar.organizer

import com.masar.organizer.core.Formatters
import com.masar.organizer.core.MediaKind
import com.masar.organizer.core.PhoneCleaner
import com.masar.organizer.core.ScannedMediaFile
import com.masar.organizer.core.VideoCompressionPreset
import com.masar.organizer.core.VideoCompressor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CompressorCoreTest {

    @Test
    fun smartBitrateNeverExceedsSourceVideoBitrate() {
        val origBytes = 10L * 1024L * 1024L // 10 MB
        val durationMs = 60_000L            // 60 s (~1.39 Mbps total)
        val targetHevc = VideoCompressor.computeSmartTargetBitrateBps(
            origBytes = origBytes,
            durationMs = durationMs,
            metadataBitrateBps = 1_400_000,
            preset = VideoCompressionPreset.BALANCED_720P,
            useHevc = true,
            keepAudio = true
        )
        assertTrue("HEVC target must be strictly lower than source", targetHevc < 800_000)

        val targetLowSource = VideoCompressor.computeSmartTargetBitrateBps(
            origBytes = 2L * 1024L * 1024L,
            durationMs = 60_000L, // ~279 kbps total
            metadataBitrateBps = 280_000,
            preset = VideoCompressionPreset.BALANCED_720P,
            useHevc = false,
            keepAudio = true
        )
        assertTrue("Target for already-small clip must drop significantly", targetLowSource < 200_000)
    }

    @Test
    fun preSkipTriggersForAlreadyOptimalClips() {
        val skip = VideoCompressor.shouldPreSkipAlreadyOptimal(
            origBytes = 1_500_000L,
            durationMs = 60_000L, // ~200 kbps
            width = 480,
            height = 360,
            preset = VideoCompressionPreset.BALANCED_720P
        )
        assertTrue(skip)

        val doNotSkipHighRes = VideoCompressor.shouldPreSkipAlreadyOptimal(
            origBytes = 30_000_000L,
            durationMs = 60_000L, // ~4 Mbps
            width = 1920,
            height = 1080,
            preset = VideoCompressionPreset.BALANCED_720P
        )
        assertFalse(doNotSkipHighRes)
    }

    @Test
    fun antiBloatGuardRejectsLargerOrBarelySmallerOutputs() {
        assertFalse(Formatters.isMeaningfullySmaller(1_000_000L, 1_100_000L))
        assertFalse(Formatters.isMeaningfullySmaller(1_000_000L, 995_000L))
        assertTrue(Formatters.isMeaningfullySmaller(1_000_000L, 600_000L))
        assertEquals(40, Formatters.computeSavedPercent(1_000_000L, 600_000L))
        assertEquals(0, Formatters.computeSavedPercent(1_000_000L, 1_200_000L))
    }

    @Test
    fun duplicateDetectionGroupsExactMatches() {
        val dir = createTempDir(prefix = "masar_test_")
        try {
            val content = "same-file-bytes-1234567890".toByteArray()
            val f1 = File(dir, "a.jpg").apply { writeBytes(content) }
            val f2 = File(dir, "b.jpg").apply { writeBytes(content) }
            val f3 = File(dir, "c.jpg").apply { writeBytes("different".toByteArray()) }

            val records = listOf(
                ScannedMediaFile("1", f1.path, f1.name, f1.length(), 1000L, MediaKind.IMAGE),
                ScannedMediaFile("2", f2.path, f2.name, f2.length(), 2000L, MediaKind.IMAGE),
                ScannedMediaFile("3", f3.path, f3.name, f3.length(), 3000L, MediaKind.IMAGE)
            )

            val groups = PhoneCleaner.findExactDuplicates(records)
            assertEquals(1, groups.size)
            assertEquals("a.jpg", groups[0].keptFile.name)
            assertEquals(1, groups[0].duplicates.size)
            assertEquals("b.jpg", groups[0].duplicates[0].name)
        } finally {
            dir.deleteRecursively()
        }
    }
}
