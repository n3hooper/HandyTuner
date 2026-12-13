// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShizukuReleaseTest {
    private val tag = "v13.6.0"
    private val asset = "shizuku-v13.6.0.r1086.2650830c-release.apk"
    private val url = "https://github.com/RikkaApps/Shizuku/releases/download/$tag/$asset"

    @Test fun selectsTheOfficialStableApk() {
        val release = ShizukuRelease.fromGitHub(response())!!
        assertEquals("13.6.0", release.label)
        assertEquals(1086L, release.versionCode)
        assertEquals(url, release.downloadUrl)
    }

    @Test fun rejectsPreviewsWrongTagsAndUnrelatedDownloads() {
        assertNull(ShizukuRelease.fromGitHub(response(prerelease = true)))
        assertNull(ShizukuRelease.fromGitHub(response(tagName = "v13.7.0")))
        assertNull(ShizukuRelease.fromGitHub(response(download = url.replace("RikkaApps", "someone-else"))))
        assertNull(ShizukuRelease.fromAsset("../$asset"))
        assertNull(ShizukuRelease.fromAsset(asset.replace("release", "debug")))
    }

    private fun response(tagName: String = tag, download: String = url, prerelease: Boolean = false) = """
        {"tag_name":"$tagName","draft":false,"prerelease":$prerelease,"assets":[
          {"name":"sources.zip","browser_download_url":"https://github.com/RikkaApps/Shizuku/archive/$tagName.zip"},
          {"name":"$asset","browser_download_url":"$download"}
        ]}
    """.trimIndent()
}
