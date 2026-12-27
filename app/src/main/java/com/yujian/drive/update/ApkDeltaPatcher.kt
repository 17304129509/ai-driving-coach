package com.yujian.drive.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Compact entry payload span inside a signed APK (`o` = byte offset, `l` = byte length, `h` = 32-char SHA-256 prefix). */
@Serializable
data class ApkBinarySpan(
    val o: Long,
    val l: Long,
    val h: String,
)

/** Published alongside each release APK as `<apkName>.delta.json` (~5-25 KB). */
@Serializable
data class ApkDeltaIndex(
    val schemaVersion: Int = 1,
    val apkName: String,
    val apkSize: Long,
    val apkSha256: String,
    val minSpanBytes: Int = 1024,
    val spans: List<ApkBinarySpan> = emptyList(),
) {
    companion object {
        private val DeltaJson = Json { ignoreUnknownKeys = true }

        fun fromJsonString(raw: String): ApkDeltaIndex? =
            runCatching { DeltaJson.decodeFromString<ApkDeltaIndex>(raw) }
                .getOrNull()
                ?.takeIf { it.schemaVersion == 1 && it.apkSize > 0L && it.apkSha256.length == 64 }
    }
}

data class SpanKey(
    val length: Long,
    val sha256Prefix32: String,
)

data class LocalCopyOp(
    val targetOffset: Long,
    val localOffset: Long,
    val length: Long,
)

data class RemoteRangeOp(
    val startOffset: Long,
    val length: Long,
) {
    val endInclusive: Long get() = startOffset + length - 1L
}

data class ApkDeltaPlan(
    val targetApkSize: Long,
    val targetSha256: String,
    val copyOps: List<LocalCopyOp>,
    val rangeOps: List<RemoteRangeOp>,
    val reusedBytes: Long,
    val downloadBytes: Long,
) {
    val savedPercent: Int
        get() = if (targetApkSize <= 0L) {
            0
        } else {
            ((reusedBytes.toDouble() / targetApkSize.toDouble()) * 100.0).toInt().coerceIn(0, 99)
        }

    val worthUsingDelta: Boolean
        get() = reusedBytes >= MIN_USEFUL_SAVED_BYTES &&
            savedPercent >= MIN_USEFUL_SAVED_PERCENT &&
            rangeOps.isNotEmpty() &&
            rangeOps.size <= MAX_RANGE_REQUESTS

    companion object {
        const val MIN_USEFUL_SAVED_BYTES = 2L * 1024L * 1024L
        const val MIN_USEFUL_SAVED_PERCENT = 10
        const val MAX_RANGE_REQUESTS = 80
    }
}

enum class DeltaStage {
    COPYING_LOCAL,
    DOWNLOADING_DELTA,
    VERIFYING,
}

data class DeltaAssemblyProgress(
    val stage: DeltaStage,
    val completedRangeCount: Int,
    val totalRangeCount: Int,
    val downloadedBytes: Long,
    val totalDownloadBytes: Long,
    val reusedBytes: Long,
) {
    val fraction: Float
        get() = when (stage) {
            DeltaStage.COPYING_LOCAL -> 0.05f
            DeltaStage.VERIFYING -> 0.99f
            DeltaStage.DOWNLOADING_DELTA -> {
                if (totalDownloadBytes <= 0L) {
                    0.95f
                } else {
                    0.05f + 0.93f * (downloadedBytes.toDouble() / totalDownloadBytes.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                }
            }
        }
}

/**
 * Pure-Kotlin ZIP Central Directory + Local File Header scanner.
 *
 * Reads the exact on-disk payload spans of an installed APK (accounting for zipalign Local File
 * Header extra padding and Data Descriptor bit-3 entries) so unchanged `.tflite` models, `.so`
 * native libraries, and unchanged DEX/resources can be reused byte-for-byte from
 * `context.applicationInfo.sourceDir`.
 */
object ApkBinarySpanScanner {
    private const val EOCD_SIGNATURE = 0x06054b50
    private const val CDH_SIGNATURE = 0x02014b50
    private const val LFH_SIGNATURE = 0x04034b50
    private const val MAX_EOCD_SEARCH = 65_557

    fun scan(apkFile: File, minSpanBytes: Long = 1024L): Map<SpanKey, Long> {
        if (!apkFile.exists() || !apkFile.canRead() || apkFile.length() < 22L) return emptyMap()
        val fileLen = apkFile.length()
        val index = HashMap<SpanKey, Long>(256)

        RandomAccessFile(apkFile, "r").use { raf ->
            val eocdPos = findEocdOffset(raf, fileLen) ?: return emptyMap()
            val eocdBuf = ByteArray(22)
            raf.seek(eocdPos)
            raf.readFully(eocdBuf)
            val eocd = ByteBuffer.wrap(eocdBuf).order(ByteOrder.LITTLE_ENDIAN)
            val cdSize = eocd.getInt(12).toLong() and 0xFFFFFFFFL
            val cdOffset = eocd.getInt(16).toLong() and 0xFFFFFFFFL
            if (cdOffset < 0L || cdSize <= 0L || cdOffset + cdSize > fileLen) return emptyMap()

            val cdBytes = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cdBytes)
            val cd = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

            val lfhBuf = ByteArray(30)
            val readBuf = ByteArray(128 * 1024)
            val md = MessageDigest.getInstance("SHA-256")
            var pos = 0

            while (pos + 46 <= cdBytes.size) {
                if (cd.getInt(pos) != CDH_SIGNATURE) break
                val compSize = cd.getInt(pos + 20).toLong() and 0xFFFFFFFFL
                val nameLen = cd.getShort(pos + 28).toInt() and 0xFFFF
                val extraLen = cd.getShort(pos + 30).toInt() and 0xFFFF
                val commentLen = cd.getShort(pos + 32).toInt() and 0xFFFF
                val lfhOffset = cd.getInt(pos + 42).toLong() and 0xFFFFFFFFL
                pos += 46 + nameLen + extraLen + commentLen

                if (compSize < minSpanBytes) continue
                if (lfhOffset + 30L > fileLen) continue

                raf.seek(lfhOffset)
                raf.readFully(lfhBuf)
                val lfh = ByteBuffer.wrap(lfhBuf).order(ByteOrder.LITTLE_ENDIAN)
                if (lfh.getInt(0) != LFH_SIGNATURE) continue
                val lfhNameLen = lfh.getShort(26).toInt() and 0xFFFF
                val lfhExtraLen = lfh.getShort(28).toInt() and 0xFFFF
                val dataStart = lfhOffset + 30L + lfhNameLen + lfhExtraLen
                if (dataStart < 0L || dataStart + compSize > fileLen) continue

                md.reset()
                raf.seek(dataStart)
                var remaining = compSize
                while (remaining > 0L) {
                    val toRead = min(remaining, readBuf.size.toLong()).toInt()
                    val n = raf.read(readBuf, 0, toRead)
                    if (n <= 0) break
                    md.update(readBuf, 0, n)
                    remaining -= n
                }
                if (remaining != 0L) continue
                val digest = md.digest()
                val hex32 = buildString(32) {
                    for (i in 0 until 16) {
                        val b = digest[i].toInt() and 0xFF
                        append(HEX_CHARS[b ushr 4])
                        append(HEX_CHARS[b and 0x0F])
                    }
                }
                index.putIfAbsent(SpanKey(compSize, hex32), dataStart)
            }
        }
        return index
    }

    private fun findEocdOffset(raf: RandomAccessFile, fileLen: Long): Long? {
        val searchLen = min(fileLen, MAX_EOCD_SEARCH.toLong()).toInt()
        val startPos = fileLen - searchLen
        val tail = ByteArray(searchLen)
        raf.seek(startPos)
        raf.readFully(tail)
        for (i in searchLen - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() &&
                tail[i + 1] == 0x4b.toByte() &&
                tail[i + 2] == 0x05.toByte() &&
                tail[i + 3] == 0x06.toByte()
            ) {
                val commentLen = (tail[i + 20].toInt() and 0xFF) or ((tail[i + 21].toInt() and 0xFF) shl 8)
                if (i + 22 + commentLen == searchLen) {
                    return startPos + i
                }
            }
        }
        return null
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}

/**
 * Computes a strict, gap-free, overlap-free byte partition of `[0, remote.apkSize)` into:
 * - [LocalCopyOp] blocks copied directly from the installed APK on device, and
 * - [RemoteRangeOp] byte ranges downloaded via HTTP `Range` from GitHub Releases.
 *
 * Dropping tiny matched spans (`< minReuseBytes`, default 32 KB) naturally coalesces fragmented
 * HTTP Range requests into ~8–25 fast sequential ranges while preserving >99% of the savings.
 */
object ApkDeltaPlanner {
    const val DEFAULT_MIN_REUSE_BYTES = 32_768L

    fun plan(
        localIndex: Map<SpanKey, Long>,
        remote: ApkDeltaIndex,
        minReuseBytes: Long = DEFAULT_MIN_REUSE_BYTES,
    ): ApkDeltaPlan {
        val copyOps = mutableListOf<LocalCopyOp>()
        var lastCopyEnd = 0L

        for (span in remote.spans.sortedBy { it.o }) {
            if (span.l < minReuseBytes) continue
            if (span.o < lastCopyEnd || span.o + span.l > remote.apkSize) continue
            val key = SpanKey(span.l, span.h.lowercase(Locale.US))
            val localOffset = localIndex[key] ?: continue
            copyOps += LocalCopyOp(
                targetOffset = span.o,
                localOffset = localOffset,
                length = span.l,
            )
            lastCopyEnd = span.o + span.l
        }

        val rangeOps = mutableListOf<RemoteRangeOp>()
        var cursor = 0L
        for (op in copyOps) {
            if (op.targetOffset > cursor) {
                rangeOps += RemoteRangeOp(startOffset = cursor, length = op.targetOffset - cursor)
            }
            cursor = op.targetOffset + op.length
        }
        if (cursor < remote.apkSize) {
            rangeOps += RemoteRangeOp(startOffset = cursor, length = remote.apkSize - cursor)
        }

        val reusedBytes = copyOps.sumOf { it.length }
        val downloadBytes = rangeOps.sumOf { it.length }
        return ApkDeltaPlan(
            targetApkSize = remote.apkSize,
            targetSha256 = remote.apkSha256.lowercase(Locale.US),
            copyOps = copyOps,
            rangeOps = rangeOps,
            reusedBytes = reusedBytes,
            downloadBytes = downloadBytes,
        )
    }

    fun planAgainstInstalledApk(
        installedApk: File,
        remote: ApkDeltaIndex,
        minReuseBytes: Long = DEFAULT_MIN_REUSE_BYTES,
    ): ApkDeltaPlan {
        val scanMin = max(remote.minSpanBytes.toLong(), minReuseBytes)
        val localIndex = ApkBinarySpanScanner.scan(installedApk, minSpanBytes = scanMin)
        return plan(localIndex, remote, minReuseBytes = minReuseBytes)
    }
}

/**
 * Reconstructs the exact signed target APK by copying matched binary spans from [localApk] and
 * streaming missing byte ranges through [fetchRange], then validating the full-file SHA-256.
 */
object ApkDeltaAssembler {

    fun assemble(
        localApk: File,
        outputFile: File,
        plan: ApkDeltaPlan,
        fetchRange: (startOffset: Long, length: Long, writeChunk: (ByteArray, Int) -> Unit) -> Unit,
        onProgress: (DeltaAssemblyProgress) -> Unit = {},
    ): Boolean {
        require(plan.reusedBytes + plan.downloadBytes == plan.targetApkSize) {
            "Delta plan byte partition mismatch"
        }
        outputFile.parentFile?.mkdirs()

        onProgress(
            DeltaAssemblyProgress(
                stage = DeltaStage.COPYING_LOCAL,
                completedRangeCount = 0,
                totalRangeCount = plan.rangeOps.size,
                downloadedBytes = 0L,
                totalDownloadBytes = plan.downloadBytes,
                reusedBytes = plan.reusedBytes,
            ),
        )

        val buf = ByteArray(128 * 1024)
        RandomAccessFile(outputFile, "rw").use { out ->
            out.setLength(plan.targetApkSize)

            // 1. Copy unchanged binary spans directly from the installed base.apk
            RandomAccessFile(localApk, "r").use { src ->
                for (op in plan.copyOps) {
                    src.seek(op.localOffset)
                    out.seek(op.targetOffset)
                    var remaining = op.length
                    while (remaining > 0L) {
                        val toRead = min(remaining, buf.size.toLong()).toInt()
                        val n = src.read(buf, 0, toRead)
                        if (n <= 0) error("读取本机安装包二进制块意外结束")
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
            }

            // 2. Fetch only the missing/changed byte ranges from remote CDN
            var downloadedTotal = 0L
            var lastEmit = 0L
            plan.rangeOps.forEachIndexed { idx, range ->
                out.seek(range.startOffset)
                var writtenForRange = 0L
                fetchRange(range.startOffset, range.length) { chunk, count ->
                    if (count > 0) {
                        out.write(chunk, 0, count)
                        writtenForRange += count
                        downloadedTotal += count
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || downloadedTotal >= plan.downloadBytes) {
                            lastEmit = now
                            onProgress(
                                DeltaAssemblyProgress(
                                    stage = DeltaStage.DOWNLOADING_DELTA,
                                    completedRangeCount = idx,
                                    totalRangeCount = plan.rangeOps.size,
                                    downloadedBytes = downloadedTotal,
                                    totalDownloadBytes = plan.downloadBytes,
                                    reusedBytes = plan.reusedBytes,
                                ),
                            )
                        }
                    }
                }
                if (writtenForRange != range.length) {
                    error("差异块 ${idx + 1}/${plan.rangeOps.size} 长度不匹配：$writtenForRange != ${range.length}")
                }
            }
        }

        // 3. Verify reconstructed APK matches exact signed SHA-256 byte-for-byte
        onProgress(
            DeltaAssemblyProgress(
                stage = DeltaStage.VERIFYING,
                completedRangeCount = plan.rangeOps.size,
                totalRangeCount = plan.rangeOps.size,
                downloadedBytes = plan.downloadBytes,
                totalDownloadBytes = plan.downloadBytes,
                reusedBytes = plan.reusedBytes,
            ),
        )
        val actualSha256 = sha256OfFile(outputFile)
        return actualSha256.equals(plan.targetSha256, ignoreCase = true)
    }

    internal fun sha256OfFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }
}
