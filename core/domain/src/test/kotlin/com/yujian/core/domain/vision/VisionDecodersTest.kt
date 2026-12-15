package com.yujian.core.domain.vision

import com.yujian.core.domain.model.LaneDetectionSource
import com.yujian.core.domain.model.VisionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.tan

class VisionDecodersTest {

    @Test
    fun letterBox_invertsCoordinatesAccurately() {
        val tf = LetterBoxTransform.compute(
            sourceWidth = 1280,
            sourceHeight = 720,
            inputWidth = 640,
            inputHeight = 640,
        )
        assertEquals(0.5, tf.scale, 1e-6)
        assertEquals(0, tf.padLeft)
        assertEquals(140, tf.padTop)

        // Center of 1280x720 -> (320, 320) in 640x640 -> back to (640, 360)
        assertEquals(640.0, tf.toSourceX(320.0), 0.5)
        assertEquals(360.0, tf.toSourceY(320.0), 0.5)
    }

    @Test
    fun yolo11Decoder_filtersVehiclesAppliesNmsAndInvertsLetterBox() {
        val tf = LetterBoxTransform.compute(1280, 720, 640, 640)
        // 4 + 8 classes, 3 anchors:
        // Anchor 0: Car (class 1) at center normalized (0.5, 0.5), w=0.2, h=0.2, score=0.9
        // Anchor 1: Duplicate overlapping Car with score=0.75 (should be suppressed by NMS)
        // Anchor 2: Person (class 0) with score=0.95 (should be filtered out from vehicle detections)
        val raw = Array(12) { FloatArray(3) }
        raw[0][0] = 0.5f; raw[1][0] = 0.5f; raw[2][0] = 0.2f; raw[3][0] = 0.2f; raw[4 + 1][0] = 0.90f
        raw[0][1] = 0.505f; raw[1][1] = 0.505f; raw[2][1] = 0.2f; raw[3][1] = 0.2f; raw[4 + 1][1] = 0.75f
        raw[0][2] = 0.2f; raw[1][2] = 0.5f; raw[2][2] = 0.1f; raw[3][2] = 0.2f; raw[4 + 0][2] = 0.95f

        val dets = YoloPostProcessor.decodeYolo11(raw, tf, scoreThreshold = 0.25)
        assertEquals(1, dets.size)
        val car = dets.first()
        assertEquals("car", car.label)
        assertEquals(0.90, car.confidence, 1e-4)
        assertEquals(640.0, car.centreX, 1.0)
    }

    @Test
    fun yolo26Decoder_parsesNmsFreeEndToEndRows() {
        val tf = LetterBoxTransform.compute(1280, 720, 640, 640)
        val rows = arrayOf(
            // [x1, y1, x2, y2, score, classId] in pixel space of 640x640
            floatArrayOf(256f, 256f, 384f, 384f, 0.86f, 2f), // Van
            floatArrayOf(10f, 200f, 50f, 300f, 0.92f, 0f), // Person (excluded)
            floatArrayOf(100f, 200f, 150f, 260f, 0.12f, 1f), // Below threshold
        )
        val dets = YoloPostProcessor.decodeYolo26EndToEnd(rows, tf, scoreThreshold = 0.25)
        assertEquals(1, dets.size)
        assertEquals("van", dets.first().label)
        assertEquals(512.0, dets.first().left, 1.0)
        assertEquals(768.0, dets.first().right, 1.0)
    }

    @Test
    fun ufldDecoder_recoversStraightLaneOffsetAndRejectsEmptyOutput() {
        val visionConfig = VisionConfig()
        val ufldConfig = UfldConfig()
        val decoder = UfldLanePostProcessor(ufldConfig, visionConfig)
        val w = ufldConfig.inputWidth
        val h = ufldConfig.inputHeight
        val g = ufldConfig.numGridCells
        val numRows = ufldConfig.rowAnchorsNorm.size
        val focalPx = (w / 2.0) / tan(visionConfig.cameraHorizontalFovDegrees * PI / 360.0)
        val horizonY = h * visionConfig.horizonRatio

        // Synthesize logits for ego offset = +0.4 m (vehicle 0.4 m right of lane centre)
        val egoOffset = 0.4
        val logits = Array(4) { Array(numRows) { FloatArray(g + 1) { -6f } } }
        for (l in 0 until 4) {
            for (r in 0 until numRows) logits[l][r][g] = 5f // default background
        }
        for (r in 0 until numRows) {
            val y = h * ufldConfig.rowAnchorsNorm[r]
            val dist = focalPx * visionConfig.cameraHeightMeters / (y - horizonY)
            val laneWidthPx = visionConfig.assumedLaneWidthMeters * focalPx / dist
            val centrePx = w / 2.0 - egoOffset * focalPx / dist
            val leftNorm = ((centrePx - laneWidthPx / 2.0) / w).coerceIn(0.02, 0.98)
            val rightNorm = ((centrePx + laneWidthPx / 2.0) / w).coerceIn(0.02, 0.98)
            val leftBin = (leftNorm * g).toInt().coerceIn(0, g - 1)
            val rightBin = (rightNorm * g).toInt().coerceIn(0, g - 1)
            logits[1][r][g] = -6f
            logits[1][r][leftBin] = 8f
            logits[2][r][g] = -6f
            logits[2][r][rightBin] = 8f
        }

        val res = decoder.decode(logits, timestampMillis = 12345L)
        assertNotNull(res.observation)
        assertEquals(LaneDetectionSource.LITERT_UFLD, res.observation!!.source)
        assertTrue("offset=${res.observation!!.offsetMeters}", abs(res.observation!!.offsetMeters!! - egoOffset) < 0.2)
        assertTrue(res.observation!!.confidence > 0.7)

        // All-background logits should return null with explicit invalidReason (triggering fallback)
        val emptyLogits = Array(4) { Array(numRows) { FloatArray(g + 1) { if (it == g) 6f else -6f } } }
        val emptyRes = decoder.decode(emptyLogits, timestampMillis = 12346L)
        assertNull(emptyRes.observation)
        assertNotNull(emptyRes.invalidReason)
    }

    @Test
    fun hybridVerifier_filtersSkyDedupesCrossClassReclassifiesAndRescuesWhenLowResource() {
        val visionConfig = VisionConfig()
        val verifier = HybridVisionVerifier(visionConfig)
        val w = 320
        val h = 180
        val focal = LeadVehicleGeometry.focalLengthPx(w, visionConfig.cameraHorizontalFovDegrees)
        val horizon = h * visionConfig.horizonRatio

        // Build a luma image with textured edges inside a 40m vehicle box
        val data = ByteArray(w * h) { 80 }
        val dist40 = 40.0
        val bot40 = horizon + focal * visionConfig.cameraHeightMeters / dist40
        val boxH40 = focal * 1.52 / dist40
        val boxW40 = focal * 1.8 / dist40
        val left40 = (160 - boxW40 / 2).toInt()
        val right40 = (160 + boxW40 / 2).toInt()
        val top40 = (bot40 - boxH40).toInt()
        for (y in top40.coerceAtLeast(1)..bot40.toInt().coerceAtMost(h - 2)) {
            for (x in left40.coerceAtLeast(1)..right40.coerceAtMost(w - 2)) {
                data[y * w + x] = if ((x + y) % 2 == 0) 200.toByte() else 30.toByte()
            }
        }
        val luma = com.yujian.core.domain.model.LumaImage(w, h, data)

        // 1. Sky false positive above horizon
        val skyFp = ObjectDetection("car", 0.70, 50.0, 5.0, 90.0, horizon - 12.0)
        // 2. Sedan-sized vehicle misread as truck + overlapping lower-score van
        val dist20 = 20.0
        val bot20 = horizon + focal * visionConfig.cameraHeightMeters / dist20
        val h20 = focal * 1.50 / dist20
        val w20 = focal * 1.80 / dist20
        val misreadTruck = ObjectDetection("truck", 0.75, 40.0, bot20 - h20, 40.0 + w20, bot20)
        val dupVan = ObjectDetection("van", 0.55, 41.0, bot20 - h20, 41.0 + w20, bot20)
        // 3. Soft-confidence distant car at 40 m with real edge texture
        val softDistant = ObjectDetection("car", 0.16, 160 - boxW40 / 2, bot40 - boxH40, 160 + boxW40 / 2, bot40)
        // 4. Giant border-touching storefront false positive (should be dropped!)
        val facadeFp = ObjectDetection("bus", 0.76, 0.0, 0.0, 50.0, h * 0.92)

        // Frame 1 without Transformer: single-frame weak candidate is NOT blindly rescued (eliminates tree FP!)
        val frame1 = verifier.verify(
            rawDetections = listOf(skyFp, misreadTruck, dupVan, softDistant, facadeFp),
            imageWidth = w,
            imageHeight = h,
            lumaImage = luma,
            lowResourceAvailable = true,
        )
        assertEquals(1, frame1.stats.horizonFiltered)
        assertEquals(1, frame1.stats.facadeFiltered)
        assertEquals(1, frame1.stats.crossClassDeduped)
        assertEquals(1, frame1.stats.sizeReclassified)
        assertEquals(0, frame1.stats.softRescued)
        assertEquals(1, frame1.detections.size)

        // Frame 2: same distant candidate persists across 2 frames -> rescued cleanly!
        val frame2 = verifier.verify(
            rawDetections = listOf(skyFp, misreadTruck, dupVan, softDistant, facadeFp),
            imageWidth = w,
            imageHeight = h,
            lumaImage = luma,
            lowResourceAvailable = true,
        )
        assertEquals(1, frame2.stats.softRescued)
        assertEquals(1, frame2.stats.temporalRescued)
        assertEquals(2, frame2.detections.size)
        assertTrue(frame2.detections.all { it.label == "car" })

        // Under high load (lowResourceAvailable = false), CV-only soft rescue is cleanly bypassed
        val highLoadResult = verifier.verify(
            rawDetections = listOf(skyFp, misreadTruck, dupVan, softDistant, facadeFp),
            imageWidth = w,
            imageHeight = h,
            lumaImage = luma,
            lowResourceAvailable = false,
        )
        assertTrue(highLoadResult.stats.bypassedForResourceBudget)
        assertEquals(0, highLoadResult.stats.softRescued)
        assertEquals(1, highLoadResult.detections.size)
    }

    @Test
    fun dfineDecoderAndSlowFastFusion_confirmWeakAndRescueMissedVehicles() {
        val rows = arrayOf(
            // [cx, cy, w, h, p_car, p_motorcycle, p_bus, p_truck]
            floatArrayOf(0.50f, 0.62f, 0.10f, 0.12f, 0.72f, 0.01f, 0.02f, 0.05f), // car
            floatArrayOf(0.505f, 0.62f, 0.10f, 0.12f, 0.10f, 0.01f, 0.02f, 0.50f), // overlapping duplicate truck -> deduped
            floatArrayOf(0.75f, 0.65f, 0.08f, 0.10f, 0.58f, 0.01f, 0.01f, 0.02f), // distant missed car
        )
        val auditDets = DfinePostProcessor.decode(rows, sourceWidth = 640, sourceHeight = 360, scoreThreshold = 0.35)
        assertEquals(2, auditDets.size)
        assertEquals("car", auditDets[0].label)

        val verifier = HybridVisionVerifier(VisionConfig())
        // 1. Weak YOLO box at center (0.16) -> confirmed by Transformer
        val weakCenter = ObjectDetection("car", 0.16, 288.0, 200.0, 352.0, 244.0)
        // 2. Newly-appearing moderate YOLO false positive on left roadside (0.35, no Transformer support) -> suppressed!
        val freshFalsePositive = ObjectDetection("car", 0.35, 30.0, 210.0, 80.0, 250.0)
        // 3. Nested split multi-detection box inside a larger high-confidence truck (0.52 inside 0.85) -> suppressed!
        val bigTruck = ObjectDetection("truck", 0.85, 110.0, 170.0, 240.0, 300.0)
        val nestedCab = ObjectDetection("car", 0.52, 125.0, 195.0, 190.0, 265.0)

        val fused = verifier.verify(
            rawDetections = listOf(weakCenter, freshFalsePositive, bigTruck, nestedCab),
            imageWidth = 640,
            imageHeight = 360,
            lumaImage = null,
            lowResourceAvailable = true,
            extraAuditDetections = auditDets,
            auditAvailable = true,
        )
        assertEquals(1, fused.stats.transformerConfirmed)
        assertEquals(1, fused.stats.transformerRescued)
        assertEquals(1, fused.stats.transformerSuppressedFp)
        assertEquals(1, fused.stats.nestedMultiDetSuppressed)
        assertEquals(3, fused.detections.size) // center car + rescued right car + big truck
    }

    @Test
    fun hybridVerifier_twoFrameTemporalPersistenceRescuesLowContrastDistantVehicle() {
        val visionConfig = VisionConfig()
        val verifier = HybridVisionVerifier(visionConfig)
        val w = 320
        val h = 180
        val focal = LeadVehicleGeometry.focalLengthPx(w, visionConfig.cameraHorizontalFovDegrees)
        val horizon = h * visionConfig.horizonRatio
        val dist55 = 55.0
        val bot = horizon + focal * visionConfig.cameraHeightMeters / dist55
        val boxH = focal * 1.55 / dist55
        val boxW = focal * 1.85 / dist55
        val det = ObjectDetection("car", 0.15, 160 - boxW / 2, bot - boxH, 160 + boxW / 2, bot)

        // Subtle contrast (~16 edge energy: below single-frame minEdgeEnergy=22, above temporal floor 14.3)
        // Use 2px-wide vertical stripes so central difference |I(x+1) - I(x-1)| = 16 at every pixel
        val data = ByteArray(w * h) { 80 }
        for (y in (bot - boxH).toInt().coerceAtLeast(1)..bot.toInt().coerceAtMost(h - 2)) {
            for (x in (160 - boxW / 2).toInt().coerceAtLeast(1)..(160 + boxW / 2).toInt().coerceAtMost(w - 2)) {
                data[y * w + x] = if ((x / 2) % 2 == 0) 96.toByte() else 80.toByte()
            }
        }
        val luma = com.yujian.core.domain.model.LumaImage(w, h, data)

        // Frame 1: single frame with weak contrast is held back (rejects single-frame flicker)
        val f1 = verifier.verify(listOf(det), w, h, luma, lowResourceAvailable = true)
        assertEquals(0, f1.detections.size)

        // Frame 2: same candidate persists -> rescued via 2-frame temporal persistence
        val f2 = verifier.verify(listOf(det), w, h, luma, lowResourceAvailable = true)
        assertEquals(1, f2.detections.size)
        assertEquals(1, f2.stats.temporalRescued)
    }
}
