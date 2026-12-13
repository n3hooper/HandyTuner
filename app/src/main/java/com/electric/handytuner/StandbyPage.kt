// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Context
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

@Composable
internal fun StandbyPage(ctx: Context) {
    val scope = rememberCoroutineScope()
    val resume = (ctx as? MainActivity)?.resumes
    var options by remember(resume) { mutableStateOf(StandbyOptions.load(ctx)) }
    var report by remember { mutableStateOf<StandbyReport?>(null) }
    var pending by remember { mutableStateOf(emptySet<StandbyControl>()) }
    var sleepManagerRunning by remember { mutableStateOf<Boolean?>(false) }
    var busy by remember { mutableStateOf(false) }
    val overlay = remember(resume) { Grants.accessibilityGranted(ctx) }

    suspend fun refreshReport() {
        val (last, waiting) = withContext(Dispatchers.IO) { StandbyReport.load(ctx) to Standby(ctx).pending() }
        report = last
        pending = waiting
    }

    fun restore() {
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { Standby(ctx).restore() }
            refreshReport()
            busy = false
        }
    }

    fun save(next: StandbyOptions) {
        StandbyOptions.save(ctx, next)
        options = next
    }

    LaunchedEffect(resume) {
        refreshReport()
        sleepManagerRunning = withContext(Dispatchers.IO) { AppConflicts.sleepManagerRunning(ctx) }
    }

    ConsolePage {
        RowGroup("Screen-off settings") {
            ToggleRow("Manage standby", options.enabled, hint = "Applies when the handheld screen turns off") {
                save(options.copy(enabled = it))
                if (!it) restore()
            }
            if (!overlay) Note("Enable the HandyTuner overlay in Android Accessibility to manage standby.", Hand.Warn)
            if (sleepManagerRunning != false) Note(
                if (sleepManagerRunning == true) "SleepManager is active. Stop it before HandyTuner can manage these settings."
                else "HandyTuner couldn’t check SleepManager. System settings will stay as they are.", Hand.Warn)
            for (control in StandbyControl.entries) {
                val title = when (control) {
                    StandbyControl.WIFI -> "Turn off Wi-Fi"
                    StandbyControl.BLUETOOTH -> "Turn off Bluetooth"
                    StandbyControl.BATTERY_SAVER -> "Use Battery Saver"
                }
                ToggleRow(title, control in options.controls) { on ->
                    val controls = if (on) options.controls + control else options.controls - control
                    save(options.copy(controls = controls))
                }
            }
            ToggleRow("Skip while charging", options.skipCharging) { save(options.copy(skipCharging = it)) }
            Note("HandyTuner restores settings it changed when you wake the device. Set CPU limits under Performance › Sleep underclock.")
        }
        RowGroup("Last standby") {
            val last = report
            if (last == null) Note("No standby recorded yet.")
            else {
                val duration = if (last.minutes == 0L) "Less than a minute" else "${last.minutes} min"
                Note(last.usedPercent?.let { "$duration · $it% battery used" } ?: "$duration · battery use unavailable")
                last.note?.let { Note(it, Hand.Warn) }
            }
            if (pending.isNotEmpty()) ActionRow("Retry restoring settings", enabled = !busy,
                hint = pending.joinToString { it.title }) { restore() }
        }
    }
}
