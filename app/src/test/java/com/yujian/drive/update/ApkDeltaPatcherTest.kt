package com.yujian.drive.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkDeltaPatcherTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeSyntheticApk(
        file: File,
        storedModelA: ByteArray,
        storedModelB: ByteArray,
        dexBytes: ByteArray,
        extraManifestText: String,
    ) {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            // Small changed file at the very beginning so every subsequent offset shifts!
            val manifestBytes = extraManifestText.toByteArray(Charsets.UTF_8)
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(manifestBytes)
            zos.closeEntry()

            // Large STORED entry #1 (mimics uncompressed .tflite model with zipalign extra bytes)
            val modelAEntry = ZipEntry("assets/yolo26n_road8_int8.tflite").apply {
                method = ZipEntry.STORED
                size = storedModelA.size.toLong()
                compressedSize = storedModelA.size.toLong()
                crc = CRC32().apply { update(storedModelA) }.value
                extra = byteArrayOf(0, 0, 0, 0)
            }
            zos.putNextEntry(modelAEntry)
            zos.write(storedModelA)
            zos.closeEntry()

            // Changed DEFLATED entry (mimics classes.dex)
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(dexBytes)
            zos.closeEntry()

            // Large STORED entry #2 (mimics uncompressed .so / .tflite model)
            val modelBEntry = ZipEntry("assets/dfine_nano_veh_int8.tflite").apply {
                method = ZipEntry.STORED
                size = storedModelB.size.toLong()
                compressedSize = storedModelB.size.toLong()
                crc = CRC32().apply { update(storedModelB) }.value
            }
            zos.putNextEntry(modelBEntry)
            zos.write(storedModelB)
            zos.closeEntry()
        }
    }

    private fun buildRemoteIndex(apkFile: File): ApkDeltaIndex {
        val localMap = ApkBinarySpanScanner.scan(apkFile, minSpanBytes = 1024L)
        val spans = localMap.entries
            .map { (key, offset) -> ApkBinarySpan(o = offset, l = key.length, h = key.sha256Prefix32) }
            .sortedBy { it.o }
        return ApkDeltaIndex(
            schemaVersion = 1,
            apkName = apkFile.name,
            apkSize = apkFile.length(),
            apkSha256 = ApkDeltaAssembler.sha256OfFile(apkFile),
            minSpanBytes = 1024,
            spans = spans,
        )
    }

    @Test
    fun deltaPatcher_reconstructsTargetApkBitForBitDespiteShiftedOffsets() {
        val rng = Random(20261227L)
        val modelA = ByteArray(180_000).also { rng.nextBytes(it) }
        val modelB = ByteArray(140_000).also { rng.nextBytes(it) }
        val oldDex = ByteArray(48_000).also { rng.nextBytes(it) }
        val newDex = ByteArray(55_000).also { rng.nextBytes(it) }

        val oldApk = File(tempFolder.root, "old.apk")
        val newApk = File(tempFolder.root, "new.apk")
        writeSyntheticApk(oldApk, modelA, modelB, oldDex, extraManifestText = "v0.0.7")
        // Longer manifest shifts EVERY offset in new.apk!
        writeSyntheticApk(newApk, modelA, modelB, newDex, extraManifestText = "v0.0.8-shifted-offsets-by-extra-bytes")

        val remoteIndex = buildRemoteIndex(newApk)
        val plan = ApkDeltaPlanner.planAgainstInstalledApk(
            installedApk = oldApk,
            remote = remoteIndex,
            minReuseBytes = 16_384L,
        )

        assertEquals(newApk.length(), plan.reusedBytes + plan.downloadBytes)
        assertEquals(modelA.size.toLong() + modelB.size.toLong(), plan.reusedBytes)
        assertTrue("Expected >75% reused, got ${plan.savedPercent}%", plan.savedPercent >= 75)
        assertTrue("Expected compact range count, got ${plan.rangeOps.size}", plan.rangeOps.size <= 4)

        val outputApk = File(tempFolder.root, "reconstructed.apk")
        var fetchedTotal = 0L
        val verified = ApkDeltaAssembler.assemble(
            localApk = oldApk,
            outputFile = outputApk,
            plan = plan,
            fetchRange = { startOffset, length, writeChunk ->
                RandomAccessFile(newApk, "r").use { raf ->
                    raf.seek(startOffset)
                    val chunk = ByteArray(length.toInt())
                    raf.readFully(chunk)
                    fetchedTotal += length
                    writeChunk(chunk, chunk.size)
                }
            },
        )

        assertTrue("Reconstructed APK must pass SHA-256 verification", verified)
        assertEquals(plan.downloadBytes, fetchedTotal)
        assertArrayEquals(newApk.readBytes(), outputApk.readBytes())
    }

    @Test
    fun deltaPatcher_detectsCorruptedRangeAndFailsSha256() {
        val rng = Random(42L)
        val modelA = ByteArray(80_000).also { rng.nextBytes(it) }
        val modelB = ByteArray(80_000).also { rng.nextBytes(it) }
        val oldDex = ByteArray(20_000).also { rng.nextBytes(it) }
        val newDex = ByteArray(22_000).also { rng.nextBytes(it) }

        val oldApk = File(tempFolder.root, "old2.apk")
        val newApk = File(tempFolder.root, "new2.apk")
        writeSyntheticApk(oldApk, modelA, modelB, oldDex, extraManifestText = "old")
        writeSyntheticApk(newApk, modelA, modelB, newDex, extraManifestText = "new-version")

        val plan = ApkDeltaPlanner.planAgainstInstalledApk(oldApk, buildRemoteIndex(newApk), minReuseBytes = 16_384L)
        val outputApk = File(tempFolder.root, "corrupted.apk")
        val verified = ApkDeltaAssembler.assemble(
            localApk = oldApk,
            outputFile = outputApk,
            plan = plan,
            fetchRange = { startOffset, length, writeChunk ->
                RandomAccessFile(newApk, "r").use { raf ->
                    raf.seek(startOffset)
                    val chunk = ByteArray(length.toInt())
                    raf.readFully(chunk)
                    // Flip one bit to simulate CDN corruption
                    chunk[0] = (chunk[0].toInt() xor 0xFF).toByte()
                    writeChunk(chunk, chunk.size)
                }
            },
        )
        assertFalse("Corrupted delta byte must fail SHA-256 check", verified)
    }

    @Test
    fun deltaIndex_parsesCompactPythonGeneratorJson() {
        val raw = """
            {"schemaVersion":1,"apkName":"yujian-v0.0.8-release-signed.apk","apkSize":53979346,"apkSha256":"ab2fbf6cab78eea3856fbfc802de4515cdcdac5f6592a5508a8807724706318f","minSpanBytes":1024,"spans":[{"o":128,"l":2783288,"h":"0123456789abcdef0123456789abcdef"}]}
        """.trimIndent()
        val parsed = ApkDeltaIndex.fromJsonString(raw)
        assertNotNull(parsed)
        assertEquals(53979346L, parsed!!.apkSize)
        assertEquals(1, parsed.spans.size)
        assertEquals(128L, parsed.spans[0].o)
        assertEquals(2783288L, parsed.spans[0].l)
    }
}
