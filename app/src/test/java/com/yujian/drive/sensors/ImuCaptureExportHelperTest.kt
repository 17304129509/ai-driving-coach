package com.yujian.drive.sensors

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImuCaptureExportHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun listAndFindCaptures_pairsCsvAndMetaJsonByTripId() {
        val dir = tempFolder.newFolder("capture")
        File(dir, "trip-trip-101.csv").writeText("wall_ms,ax,ay,az\n1,0.1,0.2,9.8\n")
        File(dir, "trip-trip-101.meta.json").writeText("""{"tripId":"trip-101"}""")
        File(dir, "trip-trip-202.csv").writeText("wall_ms,ax,ay,az\n2,0.0,0.0,9.8\n")

        val summary = ImuCaptureExportHelper.listAllCapturesInDir(dir)
        assertEquals(2, summary.sessionCount)
        assertEquals(3, summary.fileCount)

        val found = ImuCaptureExportHelper.findCaptureForTripInDir(dir, "trip-101")
        assertNotNull(found)
        assertEquals(2, found!!.files.size)
        assertNull(ImuCaptureExportHelper.findCaptureForTripInDir(dir, "missing-id"))
    }

    @Test
    fun writeZip_bundlesCsvMetaAndManifest() {
        val dir = tempFolder.newFolder("zip_src")
        val csv = File(dir, "trip-a.csv").apply { writeText("wall_ms,ax\n100,0.5\n") }
        val meta = File(dir, "trip-a.meta.json").apply { writeText("""{"tripId":"a"}""") }

        val out = ByteArrayOutputStream()
        val count = ImuCaptureExportHelper.writeZip(listOf(csv, meta), out, exportedAtMillis = 12345L)
        assertEquals(2, count)

        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        assertTrue(entries.containsKey("manifest.json"))
        assertTrue(entries["manifest.json"]!!.contains("imu_raw_capture"))
        assertEquals("wall_ms,ax\n100,0.5\n", entries["trip-a.csv"])
        assertEquals("""{"tripId":"a"}""", entries["trip-a.meta.json"])
    }
}
