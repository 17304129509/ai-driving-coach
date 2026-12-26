package com.yujian.drive.sensors

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ImuCaptureSessionFiles(
    val tripId: String,
    val csvFile: File?,
    val metaFile: File?,
) {
    val files: List<File>
        get() = listOfNotNull(csvFile, metaFile).filter { it.exists() && it.length() > 0L }

    val totalBytes: Long
        get() = files.sumOf { it.length() }

    val hasAnyFile: Boolean
        get() = files.isNotEmpty()
}

data class ImuCaptureSummary(
    val sessions: List<ImuCaptureSessionFiles>,
) {
    val sessionCount: Int get() = sessions.size
    val fileCount: Int get() = sessions.sumOf { it.files.size }
    val totalBytes: Long get() = sessions.sumOf { it.totalBytes }
    val allFiles: List<File> get() = sessions.flatMap { it.files }
}

object ImuCaptureExportHelper {

    fun captureDir(context: Context): File =
        context.applicationContext.getExternalFilesDir("capture") ?: context.applicationContext.filesDir

    fun listAllCaptures(context: Context): ImuCaptureSummary =
        listAllCapturesInDir(captureDir(context))

    internal fun listAllCapturesInDir(dir: File): ImuCaptureSummary {
        if (!dir.exists() || !dir.isDirectory) return ImuCaptureSummary(emptyList())
        val rawFiles = dir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && (it.name.endsWith(".csv") || it.name.endsWith(".meta.json")) }
            .orEmpty()
        val grouped = linkedMapOf<String, Pair<File?, File?>>()
        rawFiles.sortedByDescending { it.lastModified() }.forEach { f ->
            val name = f.name
            val (tripId, isCsv) = when {
                name.startsWith("trip-") && name.endsWith(".meta.json") ->
                    name.removePrefix("trip-").removeSuffix(".meta.json") to false
                name.startsWith("trip-") && name.endsWith(".csv") ->
                    name.removePrefix("trip-").removeSuffix(".csv") to true
                else -> return@forEach
            }
            val cur = grouped[tripId] ?: (null to null)
            grouped[tripId] = if (isCsv) f to cur.second else cur.first to f
        }
        val sessions = grouped.map { (id, pair) ->
            ImuCaptureSessionFiles(tripId = id, csvFile = pair.first, metaFile = pair.second)
        }.filter { it.hasAnyFile }
        return ImuCaptureSummary(sessions)
    }

    fun findCaptureForTrip(context: Context, tripId: String): ImuCaptureSessionFiles? =
        findCaptureForTripInDir(captureDir(context), tripId)

    internal fun findCaptureForTripInDir(dir: File, tripId: String): ImuCaptureSessionFiles? {
        if (tripId.isBlank() || !dir.exists()) return null
        val csv = File(dir, "trip-$tripId.csv").takeIf { it.exists() && it.length() > 0L }
        val meta = File(dir, "trip-$tripId.meta.json").takeIf { it.exists() && it.length() > 0L }
        val session = ImuCaptureSessionFiles(tripId = tripId, csvFile = csv, metaFile = meta)
        return session.takeIf { it.hasAnyFile }
    }

    fun suggestedAllExportFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMillis))
        return "yujian-imu-captures-$stamp.zip"
    }

    fun suggestedTripExportFileName(tripId: String): String {
        val safe = tripId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "yujian-imu-$safe.zip"
    }

    /** Writes all given capture files (`.csv` + `.meta.json`) plus a `manifest.json` into a ZIP stream. */
    fun writeZip(
        files: List<File>,
        outputStream: OutputStream,
        exportedAtMillis: Long = System.currentTimeMillis(),
    ): Int {
        val valid = files.filter { it.exists() && it.isFile && it.length() > 0L }
        require(valid.isNotEmpty()) { "没有可导出的 IMU 原始采样文件" }

        val manifestJson = buildJsonObject {
            put("app", "驭见")
            put("exportType", "imu_raw_capture")
            put("formatVersion", 1)
            put("exportedAtMillis", exportedAtMillis)
            put("fileCount", valid.size)
            putJsonArray("files") {
                valid.forEach { f ->
                    add(
                        buildJsonObject {
                            put("name", f.name)
                            put("sizeBytes", f.length())
                        },
                    )
                }
            }
        }.toString()

        val seenNames = HashSet<String>()
        ZipOutputStream(BufferedOutputStream(outputStream)).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestJson.toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            val buffer = ByteArray(64 * 1024)
            valid.forEach { file ->
                var entryName = file.name
                var suffix = 1
                while (!seenNames.add(entryName)) {
                    entryName = "${file.nameWithoutExtension}_$suffix.${file.extension}"
                    suffix++
                }
                zip.putNextEntry(ZipEntry(entryName))
                FileInputStream(file).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        zip.write(buffer, 0, n)
                    }
                }
                zip.closeEntry()
            }
        }
        return valid.size
    }

    fun exportZipToUri(context: Context, files: List<File>, destinationUri: Uri): Result<Int> = runCatching {
        val out = context.contentResolver.openOutputStream(destinationUri)
            ?: error("无法写入所选位置")
        out.use { stream -> writeZip(files, stream) }
    }

    /** Fallback for devices/emulators whose SAF document provider rejects writes (Android 10+). */
    fun saveZipToDownloads(context: Context, files: List<File>, fileName: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: error("无法打开下载输出流")
            out.use { stream -> writeZip(files, stream) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            fileName
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    fun shareZip(context: Context, files: List<File>, fileName: String): Result<Unit> = runCatching {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        exportDir.listFiles()?.forEach { old ->
            if (old.name.endsWith(".zip")) runCatching { old.delete() }
        }
        val zipFile = File(exportDir, fileName)
        FileOutputStream(zipFile).use { stream -> writeZip(files, stream) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zipFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("imu_capture_zip", uri)
        }
        context.startActivity(Intent.createChooser(intent, "分享 IMU 原始数据"))
    }
}
