package com.yujian.drive.ui.screens.trip

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TripVideoMeta(
    val file: File,
    val fileSizeBytes: Long,
    val durationMillis: Long?,
    val thumbnail: Bitmap?,
)

sealed interface VideoExportResult {
    data class SavedToGallery(val displayName: String, val relativePath: String) : VideoExportResult
    data object RequiresDocumentPicker : VideoExportResult
    data class Failed(val reason: String) : VideoExportResult
}

object TripVideoHelper {

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

    fun contentUriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, fileProviderAuthority(context), file)

    fun suggestedExportFileName(startedAtMillis: Long, sourceFile: File): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAtMillis))
        val ext = sourceFile.extension.ifBlank { "mp4" }
        return "yujian-trip-$stamp.$ext"
    }

    fun inspectVideo(file: File): TripVideoMeta {
        val size = runCatching { file.length() }.getOrDefault(0L)
        var durationMs: Long? = null
        var thumb: Bitmap? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            thumb = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            // Corrupted or non-playable file still allows inspecting size / attempting export.
        } finally {
            runCatching { retriever.release() }
        }
        return TripVideoMeta(
            file = file,
            fileSizeBytes = size,
            durationMillis = durationMs,
            thumbnail = thumb,
        )
    }

    /**
     * Exports a recorded trip MP4 to the system Gallery (`Movies/Yujian/`) using MediaStore on
     * Android 10+ (no storage permission required). On Android 8-9, signals the caller to launch
     * the system document picker (`CreateDocument`) so no legacy storage permission is needed.
     */
    fun exportToGallery(context: Context, sourceFile: File, displayName: String): VideoExportResult {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return VideoExportResult.Failed("视频文件不存在或为空")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return VideoExportResult.RequiresDocumentPicker
        }
        val relativePath = "${Environment.DIRECTORY_MOVIES}/Yujian"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val targetUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return VideoExportResult.Failed("无法在系统相册中创建视频文件")
        return try {
            val out = resolver.openOutputStream(targetUri)
                ?: throw IllegalStateException("无法打开相册输出流")
            out.use { output ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(targetUri, done, null, null)
            VideoExportResult.SavedToGallery(displayName = displayName, relativePath = relativePath)
        } catch (error: Exception) {
            runCatching { resolver.delete(targetUri, null, null) }
            VideoExportResult.Failed(error.message ?: "写入相册失败")
        }
    }

    /** Copies the recorded trip MP4 into a user-selected SAF URI (`CreateDocument`). */
    fun copyToUri(context: Context, sourceFile: File, destinationUri: Uri): Result<Long> = runCatching {
        require(sourceFile.exists() && sourceFile.length() > 0L) { "视频文件不存在或为空" }
        val out = context.contentResolver.openOutputStream(destinationUri)
            ?: error("无法写入所选位置")
        var copied = 0L
        out.use { output ->
            FileInputStream(sourceFile).use { input ->
                copied = input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        copied
    }

    fun openExternalPlayer(context: Context, sourceFile: File): Result<Unit> = runCatching {
        val uri = contentUriFor(context, sourceFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("trip_video", uri)
        }
        context.startActivity(Intent.createChooser(intent, "选择播放器打开视频"))
    }

    fun shareVideo(context: Context, sourceFile: File): Result<Unit> = runCatching {
        val uri = contentUriFor(context, sourceFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("trip_video", uri)
        }
        context.startActivity(Intent.createChooser(intent, "分享行程视频"))
    }

    fun formatFileSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.CHINA, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun formatDurationMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.CHINA, "%02d:%02d", min, sec)
    }
}
