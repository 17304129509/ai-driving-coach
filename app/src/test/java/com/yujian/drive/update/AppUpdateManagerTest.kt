package com.yujian.drive.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    private val sampleReleaseJson = """
        {
          "tag_name": "v0.0.5",
          "name": "Yujian v0.0.5",
          "body": "新增行程视频播放与导出、应用内检查更新",
          "html_url": "https://github.com/17304129509/ai-driving-coach/releases/tag/v0.0.5",
          "published_at": "2026-12-26T13:00:00Z",
          "assets": [
            {
              "name": "SHA256SUMS.txt",
              "size": 180,
              "browser_download_url": "https://example.com/SHA256SUMS.txt"
            },
            {
              "name": "yujian-v0.0.5-debug.apk",
              "size": 60000000,
              "browser_download_url": "https://example.com/yujian-v0.0.5-debug.apk"
            },
            {
              "name": "yujian-v0.0.5-debug.apk.delta.json",
              "size": 6200,
              "browser_download_url": "https://example.com/yujian-v0.0.5-debug.apk.delta.json"
            },
            {
              "name": "yujian-v0.0.5-release-signed.apk",
              "size": 52000000,
              "browser_download_url": "https://example.com/yujian-v0.0.5-release-signed.apk"
            },
            {
              "name": "yujian-v0.0.5-release-signed.apk.delta.json",
              "size": 5200,
              "browser_download_url": "https://example.com/yujian-v0.0.5-release-signed.apk.delta.json"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parseReleaseJson_matchesSigningChannel() {
        val relParsed = AppUpdateManager.parseReleaseJson(sampleReleaseJson, isDebugBuild = false)
        assertNotNull(relParsed)
        assertEquals("yujian-v0.0.5-release-signed.apk", relParsed!!.info.apkName)
        assertTrue(relParsed.info.isSignedReleaseApk)
        assertEquals("https://example.com/yujian-v0.0.5-release-signed.apk.delta.json", relParsed.info.deltaIndexUrl)
        assertEquals("https://example.com/SHA256SUMS.txt", relParsed.checksumUrl)

        val dbgParsed = AppUpdateManager.parseReleaseJson(sampleReleaseJson, isDebugBuild = true)
        assertNotNull(dbgParsed)
        assertEquals("yujian-v0.0.5-debug.apk", dbgParsed!!.info.apkName)
        assertEquals("https://example.com/yujian-v0.0.5-debug.apk.delta.json", dbgParsed.info.deltaIndexUrl)
        assertFalse(dbgParsed.info.isSignedReleaseApk)
    }

    @Test
    fun parseSha256ForFile_extractsMatchingDigest() {
        val text = """
            1ebab6dd4990c5c8730758787f886d5ee3682b2fdf24bedc0cd16d2acc429d77  yujian-v0.0.5-debug.apk
            5fe0ec575712fdd2194b8160c0855e02f766e6a23e0ec8b777004cfafbb0aaf5  yujian-v0.0.5-release-signed.apk
        """.trimIndent()
        assertEquals(
            "5fe0ec575712fdd2194b8160c0855e02f766e6a23e0ec8b777004cfafbb0aaf5",
            AppUpdateManager.parseSha256ForFile(text, "yujian-v0.0.5-release-signed.apk"),
        )
        assertEquals(null, AppUpdateManager.parseSha256ForFile(text, "missing.apk"))
    }

    @Test
    fun isRemoteNewer_comparesSemVerAndPreRelease() {
        assertTrue(AppUpdateManager.isRemoteNewer("0.0.4", "0.0.5"))
        assertTrue(AppUpdateManager.isRemoteNewer("0.0.4-dev", "0.0.5"))
        assertTrue(AppUpdateManager.isRemoteNewer("0.0.5-dev", "0.0.5"))
        assertTrue(AppUpdateManager.isRemoteNewer("0.0.9", "0.1.0"))
        assertTrue(AppUpdateManager.isRemoteNewer("0.9.9", "1.0.0"))
        assertFalse(AppUpdateManager.isRemoteNewer("0.0.5", "0.0.5"))
        assertFalse(AppUpdateManager.isRemoteNewer("0.0.6", "0.0.5"))
        assertFalse(AppUpdateManager.isRemoteNewer("1.0.0", "0.0.5"))
    }
}
