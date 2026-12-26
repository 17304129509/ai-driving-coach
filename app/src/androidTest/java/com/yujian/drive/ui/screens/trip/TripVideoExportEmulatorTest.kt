package com.yujian.drive.ui.screens.trip

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yujian.drive.ui.theme.YujianTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripVideoExportEmulatorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun fileProviderAndGalleryExport_workForTripVideo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = context.getExternalFilesDir("videos") ?: context.filesDir
        dir.mkdirs()
        val videoFile = File(dir, "yujian-emu-test-${System.currentTimeMillis()}.mp4")
        videoFile.writeBytes(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()))
        try {
            val uri = TripVideoHelper.contentUriFor(context, videoFile)
            assertEquals("content", uri.scheme)
            assertTrue(uri.authority.orEmpty().endsWith(".fileprovider"))

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val res = TripVideoHelper.exportToGallery(context, videoFile, "yujian-emu-export-test.mp4")
                assertTrue("Expected SavedToGallery, got $res", res is VideoExportResult.SavedToGallery)
            }
        } finally {
            videoFile.delete()
        }
    }

    @Test
    fun tripVideoCard_rendersPlayExportSaveShareActions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dummy = File(context.cacheDir, "dummy-ui.mp4").apply { writeBytes(ByteArray(2048)) }
        var playClicked = false
        var exportClicked = false
        var saveAsClicked = false
        var shareClicked = false
        try {
            composeRule.setContent {
                YujianTheme {
                    TripVideoCard(
                        videoFile = dummy,
                        meta = TripVideoMeta(dummy, 2048L, 42_000L, null),
                        exporting = false,
                        onPlay = { playClicked = true },
                        onExportGallery = { exportClicked = true },
                        onSaveAs = { saveAsClicked = true },
                        onShare = { shareClicked = true },
                    )
                }
            }
            composeRule.onNodeWithText("行车视频").assertIsDisplayed()
            composeRule.onNodeWithText("播放").performClick()
            composeRule.onNodeWithText("导出相册").performClick()
            composeRule.onNodeWithText("另存为").performClick()
            composeRule.onNodeWithText("分享").performClick()
            assertTrue(playClicked)
            assertTrue(exportClicked)
            assertTrue(saveAsClicked)
            assertTrue(shareClicked)
        } finally {
            dummy.delete()
        }
    }
}
