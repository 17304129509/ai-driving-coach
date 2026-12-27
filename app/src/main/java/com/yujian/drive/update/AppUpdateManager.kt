package com.yujian.drive.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.yujian.drive.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256: String?,
    val isSignedReleaseApk: Boolean,
    val deltaIndexUrl: String? = null,
    val deltaPlan: ApkDeltaPlan? = null,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: AppReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val latestTag: String) : UpdateCheckResult
    data class Failed(val reason: String) : UpdateCheckResult
}

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val resumed: Boolean = false,
    val isDelta: Boolean = false,
    val reusedBytes: Long = 0L,
    val completedChunks: Int = 0,
    val totalChunks: Int = 0,
    val stageLabel: String? = null,
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else null
}

sealed interface DownloadResult {
    data class ReadyToInstall(
        val apkFile: File,
        val sha256Verified: Boolean,
        val usedDelta: Boolean = false,
        val downloadedBytes: Long = apkFile.length(),
        val reusedBytes: Long = 0L,
    ) : DownloadResult
    data class Failed(val reason: String) : DownloadResult
}

object AppUpdateManager {

    const val DEFAULT_OWNER = "17304129509"
    const val DEFAULT_REPO = "ai-driving-coach"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$DEFAULT_OWNER/$DEFAULT_REPO/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000

    fun currentDisplayVersion(): String = BuildConfig.VERSION_NAME

    fun checkLatestRelease(
        context: Context? = null,
        currentVersionName: String = BuildConfig.VERSION_NAME,
        isDebugBuild: Boolean = BuildConfig.DEBUG,
        apiUrl: String = LATEST_RELEASE_API,
    ): UpdateCheckResult {
        return try {
            val jsonText = httpGetText(apiUrl)
            val parsed = parseReleaseJson(jsonText, isDebugBuild = isDebugBuild)
                ?: return UpdateCheckResult.Failed("最新 Release 暂未包含匹配当前安装通道的可安装 APK")

            val sha256 = parsed.checksumUrl?.let { url ->
                runCatching { httpGetText(url) }.getOrNull()
                    ?.let { body -> parseSha256ForFile(body, parsed.info.apkName) }
            }
            var release = parsed.info.copy(expectedSha256 = sha256)
            if (!isRemoteNewer(currentVersionName, release.versionName)) {
                return UpdateCheckResult.UpToDate(currentVersion = currentVersionName, latestTag = release.tagName)
            }

            // If this release published a binary span index (`<apk>.delta.json`), compare it
            // against our installed APK right away so the user sees exact incremental savings.
            val deltaUrl = release.deltaIndexUrl
            val installedApk = context?.applicationInfo?.sourceDir
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.canRead() }
            if (deltaUrl != null && installedApk != null) {
                val plan = runCatching {
                    val deltaText = httpGetText(deltaUrl)
                    val remoteIndex = ApkDeltaIndex.fromJsonString(deltaText) ?: return@runCatching null
                    if (release.expectedSha256 != null &&
                        !remoteIndex.apkSha256.equals(release.expectedSha256, ignoreCase = true)
                    ) {
                        return@runCatching null
                    }
                    ApkDeltaPlanner.planAgainstInstalledApk(installedApk, remoteIndex)
                        .takeIf { it.worthUsingDelta }
                }.getOrNull()
                if (plan != null) {
                    release = release.copy(
                        expectedSha256 = release.expectedSha256 ?: plan.targetSha256,
                        deltaPlan = plan,
                    )
                }
            }
            UpdateCheckResult.UpdateAvailable(release)
        } catch (error: Exception) {
            UpdateCheckResult.Failed(error.message?.takeIf { it.isNotBlank() } ?: "连接 GitHub 失败，请检查网络")
        }
    }

    /**
     * Downloads the release APK into app-private `updates/` storage.
     *
     * When a viable binary delta plan ([AppReleaseInfo.deltaPlan]) is present, copies unchanged
     * binary spans directly from `context.applicationInfo.sourceDir` and fetches only the missing
     * byte ranges via HTTP `Range` requests, then verifies the full-file SHA-256. If delta
     * assembly fails for any reason (e.g. CDN ignores Range or OEM altered base.apk), falls back
     * transparently to full resumable APK download.
     */
    fun downloadApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (DownloadProgress) -> Unit,
    ): DownloadResult {
        val dir = File(context.getExternalFilesDir("updates") ?: File(context.cacheDir, "updates"), "")
        dir.mkdirs()
        // Clean up older cached APKs for other versions to avoid wasting storage.
        dir.listFiles()?.forEach { existing ->
            if (existing.name != release.apkName &&
                existing.name != "${release.apkName}.part" &&
                existing.name != "${release.apkName}.delta.tmp"
            ) {
                runCatching { existing.delete() }
            }
        }

        val finalFile = File(dir, release.apkName)
        if (finalFile.exists() && finalFile.length() > 0L) {
            val matchesSize = release.apkSizeBytes <= 0L || finalFile.length() == release.apkSizeBytes
            val expected = release.expectedSha256
            if (matchesSize && (expected == null || sha256OfFile(finalFile).equals(expected, ignoreCase = true))) {
                onProgress(DownloadProgress(finalFile.length(), finalFile.length(), resumed = true))
                return DownloadResult.ReadyToInstall(finalFile, sha256Verified = expected != null)
            }
            runCatching { finalFile.delete() }
        }

        // Try true binary delta update first when planned & installed base.apk is readable.
        val plan = release.deltaPlan
        val installedApk = context.applicationInfo.sourceDir
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.canRead() }
        if (plan != null && plan.worthUsingDelta && installedApk != null) {
            val deltaResult = tryBinaryDeltaDownload(
                installedApk = installedApk,
                dir = dir,
                finalFile = finalFile,
                release = release,
                plan = plan,
                onProgress = onProgress,
            )
            if (deltaResult != null) return deltaResult
        }

        return downloadFullApkResumable(dir, finalFile, release, onProgress)
    }

    private fun tryBinaryDeltaDownload(
        installedApk: File,
        dir: File,
        finalFile: File,
        release: AppReleaseInfo,
        plan: ApkDeltaPlan,
        onProgress: (DownloadProgress) -> Unit,
    ): DownloadResult.ReadyToInstall? {
        val deltaTmp = File(dir, "${release.apkName}.delta.tmp")
        runCatching { deltaTmp.delete() }
        var resolvedCdnUrl: String? = null

        return try {
            val verified = ApkDeltaAssembler.assemble(
                localApk = installedApk,
                outputFile = deltaTmp,
                plan = plan,
                fetchRange = { startOffset, length, writeChunk ->
                    val endInclusive = startOffset + length - 1L
                    var attemptUrl = resolvedCdnUrl ?: release.apkDownloadUrl
                    var retriedFromOrigin = false
                    while (true) {
                        val (conn, finalUrl) = openRangeConnectionWithRedirects(
                            urlStr = attemptUrl,
                            rangeStart = startOffset,
                            rangeEndInclusive = endInclusive,
                        )
                        try {
                            val code = conn.responseCode
                            if (code == HttpURLConnection.HTTP_PARTIAL) {
                                resolvedCdnUrl = finalUrl
                                conn.inputStream.use { input ->
                                    val buffer = ByteArray(64 * 1024)
                                    var remaining = length
                                    while (remaining > 0L) {
                                        val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                                        val n = input.read(buffer, 0, toRead)
                                        if (n < 0) break
                                        writeChunk(buffer, n)
                                        remaining -= n
                                    }
                                    if (remaining != 0L) error("HTTP 206 流提前结束，剩余 $remaining B")
                                }
                                break
                            } else if (!retriedFromOrigin && resolvedCdnUrl != null && code in listOf(401, 403, 404, 410)) {
                                // Signed CDN URL expired; re-resolve from GitHub release URL once.
                                resolvedCdnUrl = null
                                attemptUrl = release.apkDownloadUrl
                                retriedFromOrigin = true
                            } else {
                                error("CDN 未返回 HTTP 206 Partial Content（HTTP $code）")
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                },
                onProgress = { dp ->
                    val label = when (dp.stage) {
                        DeltaStage.COPYING_LOCAL -> "正在复用本机相同二进制块…"
                        DeltaStage.DOWNLOADING_DELTA -> "增量下载差异块（${dp.completedRangeCount + 1}/${dp.totalRangeCount}）"
                        DeltaStage.VERIFYING -> "正在校验增量合成 APK 的 SHA-256…"
                    }
                    onProgress(
                        DownloadProgress(
                            downloadedBytes = dp.downloadedBytes,
                            totalBytes = dp.totalDownloadBytes,
                            resumed = false,
                            isDelta = true,
                            reusedBytes = dp.reusedBytes,
                            completedChunks = dp.completedRangeCount,
                            totalChunks = dp.totalRangeCount,
                            stageLabel = label,
                        ),
                    )
                },
            )

            val expectedSha = release.expectedSha256
            val matchesExpected = expectedSha == null ||
                ApkDeltaAssembler.sha256OfFile(deltaTmp).equals(expectedSha, ignoreCase = true)
            if (!verified || !matchesExpected) {
                runCatching { deltaTmp.delete() }
                return null
            }

            if (finalFile.exists()) runCatching { finalFile.delete() }
            if (!deltaTmp.renameTo(finalFile)) {
                deltaTmp.copyTo(finalFile, overwrite = true)
                runCatching { deltaTmp.delete() }
            }
            DownloadResult.ReadyToInstall(
                apkFile = finalFile,
                sha256Verified = true,
                usedDelta = true,
                downloadedBytes = plan.downloadBytes,
                reusedBytes = plan.reusedBytes,
            )
        } catch (_: Exception) {
            runCatching { deltaTmp.delete() }
            null
        }
    }

    private fun downloadFullApkResumable(
        dir: File,
        finalFile: File,
        release: AppReleaseInfo,
        onProgress: (DownloadProgress) -> Unit,
    ): DownloadResult {
        val partFile = File(dir, "${release.apkName}.part")
        var existingBytes = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
        if (release.apkSizeBytes > 0L && existingBytes >= release.apkSizeBytes) {
            runCatching { partFile.delete() }
            existingBytes = 0L
        }

        return try {
            val conn = openConnectionWithRedirects(release.apkDownloadUrl, rangeStart = existingBytes)
            try {
                val code = conn.responseCode
                val isPartial = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                if (code != HttpURLConnection.HTTP_OK && !isPartial) {
                    return DownloadResult.Failed("下载服务器返回 HTTP $code")
                }
                if (!isPartial && existingBytes > 0L) {
                    runCatching { partFile.delete() }
                    existingBytes = 0L
                }
                val contentLen = conn.contentLengthLong
                val totalBytes = when {
                    isPartial && contentLen > 0L -> existingBytes + contentLen
                    contentLen > 0L -> contentLen
                    release.apkSizeBytes > 0L -> release.apkSizeBytes
                    else -> -1L
                }
                var downloaded = existingBytes
                onProgress(DownloadProgress(downloaded, totalBytes, resumed = isPartial))

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (isPartial) raf.seek(existingBytes) else raf.setLength(0L)
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var lastEmit = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            raf.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastEmit = now
                                onProgress(DownloadProgress(downloaded, totalBytes, resumed = isPartial))
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }

            if (release.apkSizeBytes > 0L && partFile.length() != release.apkSizeBytes) {
                return DownloadResult.Failed("下载文件大小不完整，可点击重试继续断点续传")
            }

            val expected = release.expectedSha256
            if (expected != null) {
                val actual = sha256OfFile(partFile)
                if (!actual.equals(expected, ignoreCase = true)) {
                    runCatching { partFile.delete() }
                    return DownloadResult.Failed("安装包 SHA-256 校验未通过，已自动清理损坏文件，请重新下载")
                }
            }

            if (finalFile.exists()) runCatching { finalFile.delete() }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                runCatching { partFile.delete() }
            }
            DownloadResult.ReadyToInstall(finalFile, sha256Verified = expected != null)
        } catch (error: Exception) {
            DownloadResult.Failed(error.message?.takeIf { it.isNotBlank() } ?: "下载中断，可点击重试继续续传")
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context): Result<Unit> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    internal data class ParsedRelease(
        val info: AppReleaseInfo,
        val checksumUrl: String?,
    )

    internal fun parseReleaseJson(jsonText: String, isDebugBuild: Boolean): ParsedRelease? {
        val root = Json.parseToJsonElement(jsonText).jsonObject
        val tag = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tag.isBlank()) return null
        val versionName = tag.removePrefix("v").removePrefix("V")
        val title = root["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: tag
        val notes = root["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "https://github.com/$DEFAULT_OWNER/$DEFAULT_REPO/releases/tag/$tag"
        val publishedAt = root["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val assets = root["assets"]?.jsonArray ?: return null

        var signedRelease: Triple<String, String, Long>? = null
        var debugApk: Triple<String, String, Long>? = null
        var checksumUrl: String? = null
        val deltaUrlsByApkName = HashMap<String, String>()

        for (element in assets) {
            val item = element.jsonObject
            val name = item["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dl = item["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val size = item["size"]?.jsonPrimitive?.longOrNull ?: -1L
            if (name.isBlank() || dl.isBlank()) continue
            when {
                name.equals("SHA256SUMS.txt", ignoreCase = true) -> checksumUrl = dl
                name.endsWith(".apk.delta.json", ignoreCase = true) -> {
                    deltaUrlsByApkName[name.removeSuffix(".delta.json").lowercase(Locale.US)] = dl
                }
                name.endsWith("-release-signed.apk", ignoreCase = true) -> signedRelease = Triple(name, dl, size)
                name.endsWith("-debug.apk", ignoreCase = true) -> debugApk = Triple(name, dl, size)
            }
        }

        // Match the signing channel of the running app so Android allows in-place overwrite upgrade.
        val chosen = if (isDebugBuild) {
            debugApk ?: signedRelease
        } else {
            signedRelease ?: debugApk
        } ?: return null

        val isSigned = chosen.first.endsWith("-release-signed.apk", ignoreCase = true)
        val deltaUrl = deltaUrlsByApkName[chosen.first.lowercase(Locale.US)]
        return ParsedRelease(
            info = AppReleaseInfo(
                tagName = tag,
                versionName = versionName,
                title = title,
                notes = notes,
                htmlUrl = htmlUrl,
                publishedAt = publishedAt,
                apkName = chosen.first,
                apkDownloadUrl = chosen.second,
                apkSizeBytes = chosen.third,
                expectedSha256 = null,
                isSignedReleaseApk = isSigned,
                deltaIndexUrl = deltaUrl,
            ),
            checksumUrl = checksumUrl,
        )
    }

    internal fun parseSha256ForFile(checksumText: String, fileName: String): String? {
        checksumText.lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 2 && parts.last().removePrefix("*") == fileName) {
                val hash = parts.first()
                if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                    return hash.lowercase(Locale.US)
                }
            }
        }
        return null
    }

    internal fun isRemoteNewer(currentVersion: String, remoteVersion: String): Boolean {
        val cur = parseSemVer(currentVersion) ?: return currentVersion.trim() != remoteVersion.trim()
        val rem = parseSemVer(remoteVersion) ?: return currentVersion.trim() != remoteVersion.trim()
        for (i in 0..2) {
            if (rem[i] != cur[i]) return rem[i] > cur[i]
        }
        // Same numeric x.y.z: a clean release (e.g. 0.0.5) is newer than a pre/dev build (0.0.5-dev / 0.0.5-rc1).
        val curIsPre = currentVersion.contains('-')
        val remIsPre = remoteVersion.contains('-')
        return curIsPre && !remIsPre
    }

    private fun parseSemVer(raw: String): IntArray? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val match = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)").find(cleaned) ?: return null
        return intArrayOf(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }

    private fun sha256OfFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun httpGetText(urlStr: String): String {
        val conn = openConnectionWithRedirects(urlStr, rangeStart = 0L)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("GitHub API 返回 HTTP $code")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionWithRedirects(urlStr: String, rangeStart: Long): HttpURLConnection =
        openRangeConnectionWithRedirects(urlStr, rangeStart, rangeEndInclusive = null).first

    private fun openRangeConnectionWithRedirects(
        urlStr: String,
        rangeStart: Long,
        rangeEndInclusive: Long?,
    ): Pair<HttpURLConnection, String> {
        var currentUrl = urlStr
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "YujianAndroid/${BuildConfig.VERSION_NAME}")
                if (currentUrl.contains("api.github.com")) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                if (rangeEndInclusive != null) {
                    setRequestProperty("Range", "bytes=$rangeStart-$rangeEndInclusive")
                } else if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("重定向地址为空")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else {
                return conn to currentUrl
            }
        }
        error("重定向次数过多")
    }
}
