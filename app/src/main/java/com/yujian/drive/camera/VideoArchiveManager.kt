package com.yujian.drive.camera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.yujian.core.data.repository.TripRepository
import com.yujian.core.domain.model.AnalyzedTrip
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

sealed interface VideoArchiveJobState {
    data class Running(val stage: String, val progress: Float) : VideoArchiveJobState
    data class Completed(val manifest: VideoArchiveManifest) : VideoArchiveJobState
    data class Skipped(val reason: String) : VideoArchiveJobState
    data class Failed(val reason: String) : VideoArchiveJobState
}

/**
 * Phase 1 background event-tiered HEVC video archiver powered by Jetpack Media3 Transformer.
 *
 * Strategy:
 *   1. Clip each merged ±8s event window at crisp 720p HEVC (~1.8 Mbps) + extract a WebP keyframe
 *      so critical incident details stay 100% real pixels with zero AI hallucination.
 *   2. Transcode the full trip overview at ultra-compact 480p @ 15 fps HEVC (~320 kbps, ~2.4 MB/min).
 *   3. Atomically update `trips.videoPath` -> `overview.mp4`, write `manifest.json`, and remove the
 *      original huge raw MP4 ONLY when every stage succeeds and total size actually shrinks.
 */
@OptIn(UnstableApi::class)
class VideoArchiveManager(
    context: Context,
    private val tripRepository: TripRepository,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _jobs = MutableStateFlow<Map<String, VideoArchiveJobState>>(emptyMap())
    val jobs: StateFlow<Map<String, VideoArchiveJobState>> = _jobs.asStateFlow()

    fun archiveDirFor(tripId: String): File {
        val videosDir = appContext.getExternalFilesDir("videos") ?: appContext.filesDir
        return File(File(videosDir, "archives"), sanitizeTripId(tripId))
    }

    fun manifestFileFor(tripId: String): File = File(archiveDirFor(tripId), "manifest.json")

    fun loadManifest(tripId: String): VideoArchiveManifest? {
        val file = manifestFileFor(tripId)
        if (!file.exists()) return null
        return runCatching { VideoArchiveManifest.fromJsonString(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    fun enqueueArchive(
        trip: AnalyzedTrip,
        onFinished: ((VideoArchiveJobState) -> Unit)? = null,
    ) {
        val current = _jobs.value[trip.id]
        if (current is VideoArchiveJobState.Running) return
        scope.launch {
            val result = runArchive(trip)
            onFinished?.invoke(result)
        }
    }

    private suspend fun runArchive(trip: AnalyzedTrip): VideoArchiveJobState {
        val existing = loadManifest(trip.id)
        if (existing != null && File(existing.overviewVideoPath).exists()) {
            val state = VideoArchiveJobState.Completed(existing)
            setJobState(trip.id, state)
            return state
        }

        val rawPath = trip.videoPath?.takeIf { it.isNotBlank() }
        val sourceFile = rawPath?.let(::File)
        if (sourceFile == null || !sourceFile.exists() || sourceFile.length() <= 0L) {
            val state = VideoArchiveJobState.Skipped("未找到可归档的视频文件")
            setJobState(trip.id, state)
            return state
        }
        val originalBytes = sourceFile.length()
        if (originalBytes < MIN_ARCHIVE_SOURCE_BYTES) {
            val state = VideoArchiveJobState.Skipped("视频本身体积较小，无需压缩")
            setJobState(trip.id, state)
            return state
        }

        val workDir = File(archiveDirFor(trip.id).parentFile, "${sanitizeTripId(trip.id)}.tmp")
        val clipsDir = File(workDir, "clips")
        runCatching { workDir.deleteRecursively() }
        clipsDir.mkdirs()

        return try {
            setJobState(trip.id, VideoArchiveJobState.Running("分析视频与事件窗口…", 0.03f))
            val durationMs = probeDurationMs(sourceFile)
            val plannedClips = EventClipWindowPlanner.plan(
                tripStartedAtMillis = trip.startedAtMillis,
                videoDurationMs = durationMs,
                events = trip.events,
            )

            // Allocate 45% progress to HD event clips (if any), 55% to full overview compression.
            val clipsWeight = if (plannedClips.isEmpty()) 0f else 0.45f
            val overviewWeight = 1f - clipsWeight

            val archivedClips = mutableListOf<EventVideoClip>()
            plannedClips.forEachIndexed { index, plan ->
                val baseProgress = if (plannedClips.isEmpty()) 0f else (index.toFloat() / plannedClips.size) * clipsWeight
                val stepSpan = if (plannedClips.isEmpty()) 0f else clipsWeight / plannedClips.size
                val clipFile = File(clipsDir, "${plan.clipId}.mp4")
                val clipStage = "保留高清事件片段 ${index + 1}/${plannedClips.size}（${plan.label}）"
                setJobState(trip.id, VideoArchiveJobState.Running(clipStage, baseProgress))

                val clipMediaItem = MediaItem.Builder()
                    .setUri(Uri.fromFile(sourceFile))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(plan.startOffsetMs)
                            .setEndPositionMs(plan.endOffsetMs)
                            .build(),
                    )
                    .build()

                val clipEdited = EditedMediaItem.Builder(clipMediaItem)
                    .setRemoveAudio(true)
                    .setEffects(
                        Effects(
                            emptyList(),
                            listOf(Presentation.createForHeight(EVENT_CLIP_HEIGHT)),
                        ),
                    )
                    .build()

                transcodeSingle(
                    editedMediaItem = clipEdited,
                    outputFile = clipFile,
                    targetBitrateBps = EVENT_CLIP_BITRATE_BPS,
                ) { frac ->
                    setJobState(trip.id, VideoArchiveJobState.Running(clipStage, baseProgress + frac * stepSpan))
                }

                val keyframeFile = File(clipsDir, "${plan.clipId}.webp")
                val savedKeyframe = extractWebpKeyframe(sourceFile, plan.peakOffsetMs, keyframeFile)
                archivedClips += EventVideoClip(
                    clipId = plan.clipId,
                    eventIds = plan.eventIds,
                    label = plan.label,
                    startOffsetMs = plan.startOffsetMs,
                    endOffsetMs = plan.endOffsetMs,
                    videoPath = File(File(archiveDirFor(trip.id), "clips"), clipFile.name).absolutePath,
                    keyframePath = savedKeyframe?.let {
                        File(File(archiveDirFor(trip.id), "clips"), keyframeFile.name).absolutePath
                    },
                    sizeBytes = clipFile.length() + (savedKeyframe?.length() ?: 0L),
                )
            }

            // Full overview ultra-compact HEVC (480p @ 15fps, ~320kbps)
            val overviewFile = File(workDir, "overview.mp4")
            val overviewStage = "后台极密压缩全程视频（HEVC 480p）"
            setJobState(trip.id, VideoArchiveJobState.Running(overviewStage, clipsWeight))

            val overviewEdited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(sourceFile)))
                .setRemoveAudio(true)
                .setEffects(
                    Effects(
                        emptyList(),
                        listOf(
                            FrameDropEffect.createDefaultFrameDropEffect(OVERVIEW_FPS.toFloat()),
                            Presentation.createForHeight(OVERVIEW_HEIGHT),
                        ),
                    ),
                )
                .build()

            val exportResult = transcodeSingle(
                editedMediaItem = overviewEdited,
                outputFile = overviewFile,
                targetBitrateBps = OVERVIEW_BITRATE_BPS,
            ) { frac ->
                setJobState(
                    trip.id,
                    VideoArchiveJobState.Running(overviewStage, (clipsWeight + frac * overviewWeight).coerceAtMost(0.98f)),
                )
            }

            if (!overviewFile.exists() || overviewFile.length() <= 0L) {
                error("压缩输出文件为空")
            }

            val totalArchivedBytes = overviewFile.length() + archivedClips.sumOf { it.sizeBytes }
            if (totalArchivedBytes >= originalBytes) {
                runCatching { workDir.deleteRecursively() }
                val state = VideoArchiveJobState.Skipped("原视频码率已足够低，保留原视频")
                setJobState(trip.id, state)
                return state
            }

            // Atomically move workDir -> final archive dir, write manifest, update DB, then remove huge raw MP4.
            val finalDir = archiveDirFor(trip.id)
            runCatching { finalDir.deleteRecursively() }
            finalDir.parentFile?.mkdirs()
            if (!workDir.renameTo(finalDir)) {
                workDir.copyRecursively(finalDir, overwrite = true)
                runCatching { workDir.deleteRecursively() }
            }

            val finalOverview = File(finalDir, "overview.mp4")
            val usedCodec = exportResult.videoMimeType ?: MimeTypes.VIDEO_H265
            val manifest = VideoArchiveManifest(
                tripId = trip.id,
                archiveTier = VideoArchiveManifest.TIER_EVENT_HEVC_V1,
                codec = usedCodec,
                archivedAtMillis = System.currentTimeMillis(),
                originalBytes = originalBytes,
                archivedBytes = totalArchivedBytes,
                overviewVideoPath = finalOverview.absolutePath,
                overviewBitrateKbps = OVERVIEW_BITRATE_BPS / 1000,
                overviewFps = OVERVIEW_FPS,
                eventClips = archivedClips,
                backendEnhanced = false,
            )
            File(finalDir, "manifest.json").writeText(manifest.toJsonString(), Charsets.UTF_8)

            tripRepository.updateTripVideoPath(trip.id, finalOverview.absolutePath)
            if (sourceFile.canonicalPath != finalOverview.canonicalPath) {
                runCatching { sourceFile.delete() }
            }

            val done = VideoArchiveJobState.Completed(manifest)
            setJobState(trip.id, done)
            done
        } catch (error: Exception) {
            runCatching { workDir.deleteRecursively() }
            val failed = VideoArchiveJobState.Failed(error.message ?: "视频归档失败，已保留原视频")
            setJobState(trip.id, failed)
            failed
        }
    }

    private suspend fun transcodeSingle(
        editedMediaItem: EditedMediaItem,
        outputFile: File,
        targetBitrateBps: Int,
        onProgress: (Float) -> Unit,
    ): ExportResult {
        val deferred = CompletableDeferred<ExportResult>()
        val progressHolder = ProgressHolder()
        var poller: Runnable? = null

        withContext(Dispatchers.Main) {
            val encoderFactory = DefaultEncoderFactory.Builder(appContext)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(targetBitrateBps)
                        .build(),
                )
                .setEnableFallback(true)
                .build()

            val transformer = Transformer.Builder(appContext)
                .setVideoMimeType(MimeTypes.VIDEO_H265)
                .setEncoderFactory(encoderFactory)
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            poller?.let { mainHandler.removeCallbacks(it) }
                            onProgress(1f)
                            deferred.complete(exportResult)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            poller?.let { mainHandler.removeCallbacks(it) }
                            deferred.completeExceptionally(exportException)
                        }
                    },
                )
                .build()

            poller = object : Runnable {
                override fun run() {
                    if (deferred.isCompleted) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((progressHolder.progress / 100f).coerceIn(0f, 1f))
                    }
                    mainHandler.postDelayed(this, 300L)
                }
            }

            runCatching {
                transformer.start(editedMediaItem, outputFile.absolutePath)
                mainHandler.postDelayed(poller!!, 300L)
            }.onFailure { err ->
                poller?.let { mainHandler.removeCallbacks(it) }
                deferred.completeExceptionally(err)
            }
        }
        return deferred.await()
    }

    private fun probeDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractWebpKeyframe(sourceFile: File, offsetMs: Long, targetFile: File): File? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(sourceFile.absolutePath)
            val bmp = retriever.getFrameAtTime(offsetMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            FileOutputStream(targetFile).use { out ->
                bmp.compress(fmt, 82, out)
            }
            bmp.recycle()
            targetFile.takeIf { it.exists() && it.length() > 0L }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun setJobState(tripId: String, state: VideoArchiveJobState) {
        _jobs.update { it + (tripId to state) }
    }

    private fun sanitizeTripId(tripId: String): String =
        tripId.replace(Regex("[^A-Za-z0-9._-]"), "_")

    companion object {
        private const val MIN_ARCHIVE_SOURCE_BYTES = 2L * 1024L * 1024L // Skip tiny <2MB clips
        private const val OVERVIEW_HEIGHT = 480
        private const val OVERVIEW_FPS = 15
        private const val OVERVIEW_BITRATE_BPS = 320_000 // ~2.4 MB/min
        private const val EVENT_CLIP_HEIGHT = 720
        private const val EVENT_CLIP_BITRATE_BPS = 1_800_000 // Crisp real-pixel incident window
    }
}
