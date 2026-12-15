package com.yujian.drive.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yujian.core.domain.model.LaneDetectionSource
import com.yujian.core.domain.model.LumaImage
import com.yujian.core.domain.model.VisionModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class VisionModelsEmulatorTest {

    @Test
    fun allVehicleBackends_initializeSwitchAndMeasureLatencyAndHybridGating() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roadBitmap = createSyntheticDashcamBitmap(width = 640, height = 360)
        val luma = bitmapToLuma(roadBitmap, targetW = 160, targetH = 90)
        val detector = VehicleDetector(context, preferredBackend = VehicleDetectorBackend.YOLO11N)
        try {
            val metricsReport = StringBuilder()
            metricsReport.append("DEVICE=${Build.MODEL} API=${Build.VERSION.SDK_INT} ABI=${Build.SUPPORTED_ABIS.firstOrNull()}\n")

            val backends = listOf(
                VehicleDetectorBackend.YOLO11N,
                VehicleDetectorBackend.YOLO26N,
                VehicleDetectorBackend.EFFICIENTDET_LITE0,
            )

            for (backend in backends) {
                val memBeforeKb = Debug.getNativeHeapAllocatedSize() / 1024L
                val status = if (backend == VehicleDetectorBackend.YOLO11N) {
                    detector.initialize()
                    detector.status.value
                } else {
                    detector.switchBackend(backend)
                }
                val memAfterKb = Debug.getNativeHeapAllocatedSize() / 1024L
                assertEquals("Backend $backend should be READY", VisionModelState.READY, status.state)
                assertEquals(backend, status.activeBackend)
                assertTrue(detector.available)

                // Warmup 3 frames
                repeat(3) {
                    detector.detectWithMeta(roadBitmap, lumaImage = luma, lowResourceAvailable = true)
                }

                // Measure 12 frames in low-resource mode
                val latencies = mutableListOf<Double>()
                var lastRes: VehicleDetectionResult? = null
                repeat(12) {
                    val res = detector.detectWithMeta(roadBitmap, lumaImage = luma, lowResourceAvailable = true)
                    latencies += res.latencyMs
                    lastRes = res
                }
                latencies.sort()
                val p50 = latencies[latencies.size / 2]
                val p95 = latencies[((latencies.size - 1) * 0.95).toInt()]
                val afterStatus = detector.status.value

                assertTrue("Measured latency must be positive for $backend", p50 > 0.0)
                if (backend != VehicleDetectorBackend.EFFICIENTDET_LITE0) {
                    assertNotNull("HybridCV stats should be present for $backend", lastRes?.hybridStats)
                    assertTrue("Latency P50 must meet <= 120ms budget on emulator, got $p50", p50 <= 120.0)
                    if (p50 <= 110.0) {
                        assertTrue("HybridCV should activate automatically when latency/memory load is low", afterStatus.lastHybridActive)
                    }
                    // Verify low-resource gating when forced into high-load / economy mode
                    val highLoadRes = detector.detectWithMeta(roadBitmap, lumaImage = luma, lowResourceAvailable = false)
                    assertTrue(
                        "HybridCV soft-rescue must auto-bypass when lowResourceAvailable=false",
                        highLoadRes.hybridStats?.bypassedForResourceBudget == true,
                    )
                    assertFalse(detector.status.value.lastHybridActive)
                }

                val line = String.format(
                    Locale.US,
                    "BACKEND=%s coldMs=%s warmMs=%s p50Ms=%.2f p95Ms=%.2f nativeHeapDeltaKB=%d hybridActiveLowLoad=%s dets=%d",
                    backend.id,
                    status.coldStartMillis?.toString() ?: "-",
                    status.warmStartMillis?.toString() ?: "-",
                    p50,
                    p95,
                    memAfterKb - memBeforeKb,
                    afterStatus.lastHybridActive,
                    lastRes?.detections?.size ?: 0,
                )
                Log.i(TAG, line)
                metricsReport.append(line).append('\n')
            }

            // Switch back to default YOLO11N and verify warm start works cleanly
            val backStatus = detector.switchBackend(VehicleDetectorBackend.YOLO11N)
            assertEquals(VisionModelState.READY, backStatus.state)
            assertEquals(VehicleDetectorBackend.YOLO11N, backStatus.activeBackend)
            assertNotNull(backStatus.warmStartMillis)
            Log.i(TAG, "BENCHMARK_SUMMARY_BEGIN\n${metricsReport}BENCHMARK_SUMMARY_END")
        } finally {
            detector.close()
            roadBitmap.recycle()
        }
    }

    @Test
    fun ufldLaneDetector_initializesRunsFastAndFallsBackGracefully() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roadBitmap = createSyntheticDashcamBitmap(width = 640, height = 360)
        val luma = bitmapToLuma(roadBitmap, targetW = 160, targetH = 90)
        val blankBitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(18, 18, 22))
        }
        val blankLuma = bitmapToLuma(blankBitmap, targetW = 160, targetH = 90)

        val laneDetector = HybridLaneDetector(context)
        try {
            laneDetector.initialize()
            val initStatus = laneDetector.status.value
            assertEquals(VisionModelState.READY, initStatus.state)
            assertTrue("Bundled ufld_lite_int8.tflite must initialize", laneDetector.neuralAvailable)

            // Warmup + measure 15 frames
            repeat(3) { idx ->
                laneDetector.detect(roadBitmap, luma, timestampMillis = 1000L + idx * 100L)
            }
            val latencies = mutableListOf<Double>()
            repeat(15) { idx ->
                laneDetector.detect(roadBitmap, luma, timestampMillis = 2000L + idx * 100L)
                laneDetector.status.value.lastInferenceMs?.let { latencies += it }
            }
            latencies.sort()
            val p50 = latencies[latencies.size / 2]
            val p95 = latencies[((latencies.size - 1) * 0.95).toInt()]
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "UFLD_LANE p50Ms=%.2f p95Ms=%.2f neuralFrames=%d fallbackFrames=%d unknownFrames=%d",
                    p50,
                    p95,
                    laneDetector.status.value.neuralSuccessFrames,
                    laneDetector.status.value.fallbackFrames,
                    laneDetector.status.value.unknownFrames,
                ),
            )
            assertTrue("UFLD P95 should stay lightweight (< 80ms), actual=$p95", p95 < 80.0)

            // Dark unjudgable frame should not crash and must return UNKNOWN or valid low-confidence fallback
            val darkObs = laneDetector.detect(blankBitmap, blankLuma, timestampMillis = 5000L)
            assertTrue(
                "Dark blank frame must either report UNKNOWN or have non-connected state",
                darkObs.source == LaneDetectionSource.UNKNOWN || !darkObs.connected,
            )

            // Manual switch to geometric baseline
            laneDetector.setNeuralEnabled(false)
            val geomObs = laneDetector.detect(roadBitmap, luma, timestampMillis = 6000L)
            assertTrue(
                "When neural disabled, source must be GEOMETRIC or UNKNOWN",
                geomObs.source == LaneDetectionSource.GEOMETRIC || geomObs.source == LaneDetectionSource.UNKNOWN,
            )
            assertNotNull(geomObs.fallbackReason)
        } finally {
            laneDetector.close()
            roadBitmap.recycle()
            blankBitmap.recycle()
        }
    }

    @Test
    fun transformerAuditor_lazyLoadsPureBuiltinLiteRtAndAuditsAtLowFrequency() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roadBitmap = createSyntheticDashcamBitmap(width = 640, height = 360)
        val auditor = TransformerAuditor(context, numThreads = 2)
        try {
            val status = auditor.initializeBlocking()
            assertEquals("D-FINE-Nano auditor must be READY on pure LiteRT builtins", VisionModelState.READY, status.state)
            assertTrue(auditor.ready)

            // Warmup + measure 5 low-frequency audit passes
            auditor.auditBlocking(roadBitmap)
            val times = mutableListOf<Double>()
            repeat(5) {
                auditor.auditBlocking(roadBitmap)
                auditor.status.value.lastInferenceMs?.let { times += it }
            }
            times.sort()
            val p50 = times[times.size / 2]
            val p95 = times.last()
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "TRANSFORMER_AUDITOR model=%s lazyLoadMs=%s p50Ms=%.2f p95Ms=%.2f audits=%d",
                    status.modelVersion,
                    status.lazyLoadMillis?.toString() ?: "-",
                    p50,
                    p95,
                    auditor.status.value.auditsCompleted,
                ),
            )
            // Runs asynchronously at ~1 Hz (900ms interval), so < 600ms on emulator guarantees zero backlog
            assertTrue("D-FINE-Nano audit P50 should stay under 600ms on emulator, got $p50", p50 < 600.0)
        } finally {
            auditor.close()
            roadBitmap.recycle()
        }
    }

    private fun createSyntheticDashcamBitmap(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Sky
        p.color = Color.rgb(135, 178, 225)
        c.drawRect(0f, 0f, width.toFloat(), height * 0.48f, p)
        // Asphalt road
        p.color = Color.rgb(66, 70, 76)
        c.drawRect(0f, height * 0.48f, width.toFloat(), height.toFloat(), p)
        // Bright lane lines converging toward vanishing point
        p.color = Color.rgb(240, 240, 232)
        p.strokeWidth = 6f
        c.drawLine(width * 0.46f, height * 0.50f, width * 0.14f, height.toFloat(), p)
        c.drawLine(width * 0.54f, height * 0.50f, width * 0.86f, height.toFloat(), p)
        // Lead car silhouette in center lane
        p.color = Color.rgb(42, 48, 60)
        c.drawRect(width * 0.43f, height * 0.54f, width * 0.57f, height * 0.69f, p)
        p.color = Color.rgb(190, 205, 220)
        c.drawRect(width * 0.45f, height * 0.56f, width * 0.55f, height * 0.61f, p)
        p.color = Color.rgb(220, 40, 40)
        c.drawRect(width * 0.44f, height * 0.63f, width * 0.465f, height * 0.655f, p)
        c.drawRect(width * 0.535f, height * 0.63f, width * 0.56f, height * 0.655f, p)
        return bmp
    }

    private fun bitmapToLuma(bitmap: Bitmap, targetW: Int, targetH: Int): LumaImage {
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        val pixels = IntArray(targetW * targetH)
        scaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (scaled !== bitmap) scaled.recycle()
        val data = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            data[i] = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255).toByte()
        }
        return LumaImage(targetW, targetH, data)
    }

    companion object {
        private const val TAG = "VisionEmulatorTest"
    }
}
