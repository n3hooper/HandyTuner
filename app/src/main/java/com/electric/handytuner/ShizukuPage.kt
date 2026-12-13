// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.kei.pulse.root.ShizukuShell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

@Composable
internal fun ShizukuPage(ctx: Context) {
    val scope = rememberCoroutineScope()
    val resumes = (ctx as? MainActivity)?.resumes
    val bundled = remember { ShizukuInstaller.bundled(ctx) }
    val installed = remember(resumes) { ShizukuInstaller.installed(ctx) }
    val official = remember(installed) { installed == null || ShizukuInstaller.official(installed) }
    val installedCode = installed?.longVersionCode ?: 0L
    var available by remember { mutableStateOf(bundled) }
    var busy by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var running by remember(resumes) { mutableStateOf(ShizukuShell.running()) }
    var allowed by remember(resumes) { mutableStateOf(ShizukuShell.ready()) }

    DisposableEffect(resumes) {
        val received = Shizuku.OnBinderReceivedListener { running = true; allowed = ShizukuShell.ready() }
        val dead = Shizuku.OnBinderDeadListener { running = false; allowed = false }
        val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> allowed = ShizukuShell.ready() }
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        onDispose {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(permission)
        }
    }

    suspend fun check(force: Boolean) {
        if (busy != null) return
        busy = "Checking GitHub for updates…"
        note = null
        try {
            val latest = withContext(Dispatchers.IO) { ShizukuInstaller.latest(ctx, force) }
            available = if (latest.versionCode > bundled.versionCode) latest else bundled
            if (available.versionCode <= installedCode) note = "Shizuku is up to date."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("HandyTuner", "Shizuku update check failed", e)
            note = "Couldn't check GitHub for Shizuku updates."
        } finally {
            busy = null
        }
    }

    LaunchedEffect(installedCode, official) {
        if (installed != null && official) check(force = false)
    }

    fun open(intent: Intent, error: String) {
        runCatching { ctx.startActivity(intent) }.onFailure { note = error }
    }

    fun install(release: ShizukuRelease) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            note = "Allow installs from HandyTuner in Android Settings, then return and try again."
            open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")),
                "Couldn't open Android's install permission settings.")
            return
        }
        scope.launch {
            busy = "Preparing Shizuku for Android's installer…"
            note = null
            try {
                val apk = withContext(Dispatchers.IO) { ShizukuInstaller.prepare(ctx, release) }
                open(ShizukuInstaller.installIntent(ctx, apk), "Couldn't open Android's package installer.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("HandyTuner", "Shizuku installation could not be prepared", e)
                note = "Couldn't prepare a verified Shizuku APK. Check again or use the setup guide."
            } finally {
                busy = null
            }
        }
    }

    ConsolePage {
        RowGroup("Shizuku") {
            (busy ?: note)?.let { Note(it) }
            if (installed != null) {
                val launch = ctx.packageManager.getLaunchIntentForPackage(ShizukuInstaller.PACKAGE)
                if (launch != null) ActionRow("Open Shizuku", value = installed.versionName?.substringBefore(".r"),
                    hint = if (running) "Running" else "Start Shizuku to enable the controller helper") {
                    open(launch, "Couldn't open Shizuku.")
                }
                if (running && !allowed) ActionRow("Allow HandyTuner", hint = "Grant access in Shizuku") {
                    ShizukuShell.requestPermission()
                }
            }
            if (official) {
                if (available.versionCode > installedCode) ActionRow(
                    if (installed == null) "Install Shizuku" else "Update Shizuku",
                    value = available.label,
                    hint = if (available.asset == bundled.asset) "Bundled copy · Android asks you to confirm"
                    else "Download from RikkaApps · Android asks you to confirm",
                    enabled = busy == null,
                ) { install(available) }
                ActionRow("Check for updates", hint = "Look up the latest stable release on GitHub", enabled = busy == null) {
                    scope.launch { check(force = true) }
                }
            } else {
                Note("Update this Shizuku installation through its original source.")
            }
            ActionRow("Shizuku setup guide", hint = "Pair and start Shizuku using wireless debugging") {
                open(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/guide/setup/")), "Couldn't open the setup guide.")
            }
        }
    }
}
