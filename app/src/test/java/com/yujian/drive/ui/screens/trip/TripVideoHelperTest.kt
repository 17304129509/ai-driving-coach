package com.yujian.drive.ui.screens.trip

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripVideoHelperTest {

    @Test
    fun formatHelpers_formatSizeAndDurationCleanly() {
        assertEquals("512 B", TripVideoHelper.formatFileSize(512L))
        assertEquals("256 KB", TripVideoHelper.formatFileSize(256L * 1024L))
        assertEquals("12.5 MB", TripVideoHelper.formatFileSize((12.5 * 1024 * 1024).toLong()))
        assertEquals("00:00", TripVideoHelper.formatDurationMs(0L))
        assertEquals("01:05", TripVideoHelper.formatDurationMs(65_000L))
    }

    @Test
    fun suggestedExportFileName_keepsMp4Extension() {
        val name = TripVideoHelper.suggestedExportFileName(1_700_000_000_000L, File("yujian-123.mp4"))
        assertTrue(name.startsWith("yujian-trip-"))
        assertTrue(name.endsWith(".mp4"))
    }
}
