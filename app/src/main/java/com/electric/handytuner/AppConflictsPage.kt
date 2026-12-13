// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AppConflictsPage(act: MainActivity) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<AppConflicts.Status?>(null) }
    var last by remember { mutableStateOf<AppConflicts.ProfileCheck?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    suspend fun refresh() {
        val (apps, check) = withContext(Dispatchers.IO) { AppConflicts.status(act) to AppConflicts.loadCheck(act) }
        status = apps
        last = check
    }
    fun open(intent: Intent) {
        if (runCatching { act.startActivity(intent) }.isFailure) result = "Couldn't open Android settings."
    }
    fun appInfo(pkg: String) = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))

    LaunchedEffect(act.resumes) { refresh() }
    ConsolePage {
        RowGroup("Overlapping controls") {
            val apps = status
            if (apps == null) Note("Checking installed apps…")
            else {
                if (!apps.handyTuner) Note("Turn on the HandyTuner overlay to apply profiles and manage standby.", Hand.Warn)
                if (apps.odinToolsWatcher) {
                    ActionRow("Turn off OdinTools watcher", value = "On", enabled = apps.handyTuner && !busy,
                        hint = "Stops OdinTools from applying its per-game overrides",
                        confirm = "turn off the watcher") {
                        busy = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { AppConflicts.disableOdinToolsWatcher(act) }
                            result = if (ok) null else "Use Accessibility to turn off the OdinTools watcher."
                            refresh()
                            busy = false
                        }
                    }
                } else Note(if (apps.odinTools) "OdinTools watcher is off." else "OdinTools is absent.")

                if (apps.odinAssistantWatcher) Note("Odin Assistant’s game watcher is on. Turn it off in Accessibility.", Hand.Warn)
                else Note("Odin Assistant’s game watcher is off.")

                if (apps.sleepManager) {
                    val state = when (apps.sleepManagerRunning) {
                        true -> "Standby service running"
                        false -> "Standby service idle"
                        null -> "Standby service status unavailable"
                    }
                    ActionRow("SleepManager app info", hint = state) { appInfo(AppConflicts.SLEEP_MANAGER) }
                } else Note("SleepManager is absent.")

                if (apps.standalonePulse) ActionRow("Standalone PULSE app info",
                    hint = "HandyTuner already includes PULSE") { appInfo(AppConflicts.STANDALONE_PULSE) }
            }
            ActionRow("Open Accessibility", hint = "Review which game watchers are enabled") {
                open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            result?.let { Note(it) }
        }
        RowGroup("Last per-game check") {
            val check = last
            if (check == null) Note("Play a game with the HandyTuner overlay enabled to check its active preset.")
            else {
                val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(check.checkedAt))
                Note("${check.game} · ${check.preset} · $date")
                if (check.findings.isEmpty()) Note("The checked settings match the preset.")
                else check.findings.forEach { Note(it, Hand.Warn) }
            }
        }
    }
}
