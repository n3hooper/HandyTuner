// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class ShizukuRelease private constructor(val tag: String, val asset: String, val versionCode: Long) {
    val label get() = tag.removePrefix("v")
    val downloadUrl get() = "https://github.com/RikkaApps/Shizuku/releases/download/$tag/$asset"

    companion object {
        private val apkName = Regex("""shizuku-(v[0-9]+\.[0-9]+\.[0-9]+)\.r([0-9]+)\.[0-9a-f]+-release\.apk""")

        fun fromAsset(name: String): ShizukuRelease? {
            val match = apkName.matchEntire(name) ?: return null
            val code = match.groupValues[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
            return ShizukuRelease(match.groupValues[1], name, code)
        }

        fun fromGitHub(body: String): ShizukuRelease? {
            val json = JSONObject(body)
            if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
            val tag = json.optString("tag_name")
            val assets = json.optJSONArray("assets") ?: return null
            return (0 until assets.length()).firstNotNullOfOrNull { i ->
                val asset = assets.optJSONObject(i) ?: return@firstNotNullOfOrNull null
                fromAsset(asset.optString("name"))?.takeIf {
                    it.tag == tag && asset.optString("browser_download_url") == it.downloadUrl
                }
            }
        }
    }
}

class ShizukuApkProvider : FileProvider()

internal object ShizukuInstaller {
    const val PACKAGE = "moe.shizuku.privileged.api"
    private const val CERTIFICATE = "268b5590e868fb08bae7e0ac413564cd1ff88f5ccff74af9dbd0dc918e30db30"
    private const val LATEST = "https://api.github.com/repos/RikkaApps/Shizuku/releases/latest"
    private const val CACHE_MS = 24 * 60 * 60 * 1_000L
    private const val MAX_APK_BYTES = 32 * 1024 * 1024L
    private val signingFlags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())

    fun bundled(ctx: Context): ShizukuRelease =
        checkNotNull(ShizukuRelease.fromAsset(ctx.getString(R.string.bundled_shizuku_apk)))

    fun installed(ctx: Context): PackageInfo? = try {
        ctx.packageManager.getPackageInfo(PACKAGE, signingFlags)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun official(info: PackageInfo): Boolean {
        val signing = info.signingInfo ?: return false
        if (signing.hasMultipleSigners()) return false
        return signing.signingCertificateHistory.orEmpty().any { certificate ->
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())
            digest.joinToString("") { "%02x".format(it) } == CERTIFICATE
        }
    }

    /** Called off the UI thread. A successful automatic check is reused for a day. */
    fun latest(ctx: Context, force: Boolean): ShizukuRelease {
        val prefs = ctx.getSharedPreferences("shizuku-releases", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong("checked", 0L) in 0 until CACHE_MS) {
            prefs.getString("asset", null)?.let { ShizukuRelease.fromAsset(it) }?.let { return it }
        }

        val release = fetch(LATEST, "application/vnd.github+json") { input ->
            val response = ByteArrayOutputStream()
            input.copyBounded(response, 256 * 1024L)
            ShizukuRelease.fromGitHub(response.toString(Charsets.UTF_8.name()))
        } ?: throw IOException("The Shizuku release did not contain a supported APK")
        prefs.edit().putLong("checked", now).putString("asset", release.asset).apply()
        return release
    }

    /** Verify the package, its signing lineage and its version before handing it to Android. */
    fun prepare(ctx: Context, release: ShizukuRelease): File {
        val directory = File(ctx.cacheDir, "shizuku-apks").apply { mkdirs() }
        val temporary = File.createTempFile("download-", ".apk", directory)
        val target = File(directory, release.asset)
        try {
            temporary.outputStream().use { output ->
                if (release.asset == bundled(ctx).asset) {
                    ctx.assets.open("shizuku/bundled.apk").use { it.copyBounded(output, MAX_APK_BYTES) }
                } else {
                    fetch(release.downloadUrl, "application/octet-stream") { it.copyBounded(output, MAX_APK_BYTES) }
                }
            }
            val info = ctx.packageManager.getPackageArchiveInfo(temporary.path, signingFlags)
            if (info == null || info.packageName != PACKAGE || !official(info) || info.longVersionCode != release.versionCode) {
                throw IOException("The APK did not match the signed Shizuku release")
            }
            val current = installed(ctx)
            if (current != null && (!official(current) || current.longVersionCode >= info.longVersionCode)) {
                throw IOException("This Shizuku APK cannot update the installed version")
            }
            Files.move(temporary.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return target
        } finally {
            temporary.delete()
        }
    }

    fun installIntent(ctx: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.shizuku-apk", apk)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun <T> fetch(url: String, accept: String, read: (InputStream) -> T): T {
        val connection = (URI(url).toURL().openConnection() as HttpsURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "HandyTuner")
            setRequestProperty("Accept", accept)
        }
        return try {
            if (connection.responseCode != 200) throw IOException("GitHub HTTP ${connection.responseCode}")
            connection.inputStream.use(read)
        } finally {
            connection.disconnect()
        }
    }

    private fun InputStream.copyBounded(output: OutputStream, limit: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return
            total += count
            if (total > limit) throw IOException("Shizuku download exceeded the size limit")
            output.write(buffer, 0, count)
        }
    }
}
