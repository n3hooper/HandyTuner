// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Context
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class StandbyControl(val title: String, val sleepValue: Boolean) {
    WIFI("Wi-Fi", false),
    BLUETOOTH("Bluetooth", false),
    BATTERY_SAVER("Battery Saver", true);

    fun read(ctx: Context): Boolean? = when (this) {
        WIFI -> when (ctx.getSystemService(WifiManager::class.java).wifiState) {
            WifiManager.WIFI_STATE_ENABLED -> true
            WifiManager.WIFI_STATE_DISABLED -> false
            else -> null
        }
        BLUETOOTH -> when (Settings.Global.getInt(ctx.contentResolver, Settings.Global.BLUETOOTH_ON, -1)) {
            1 -> true
            0 -> false
            else -> null
        }
        BATTERY_SAVER -> ctx.getSystemService(PowerManager::class.java).isPowerSaveMode
    }

    fun write(value: Boolean): Boolean = PServer.ok(when (this) {
        WIFI -> "svc wifi ${if (value) "enable" else "disable"}"
        // svc bluetooth prints a status line before PServer.ok's success marker.
        BLUETOOTH -> "svc bluetooth ${if (value) "enable" else "disable"} >/dev/null 2>&1"
        BATTERY_SAVER -> "cmd power set-mode ${if (value) 1 else 0}"
    })
}

internal data class StandbyOptions(
    val enabled: Boolean = false,
    val controls: Set<StandbyControl> = emptySet(),
    val skipCharging: Boolean = true,
) {
    /** Record only settings that HandyTuner intends to change, and only from a known starting state. */
    fun changes(read: (StandbyControl) -> Boolean?): Set<StandbyControl> =
        controls.filterTo(mutableSetOf()) { read(it) == !it.sleepValue }

    companion object {
        private fun file(ctx: Context) = File(ctx.filesDir, "standby-options.json")

        fun load(ctx: Context): StandbyOptions = readJson(file(ctx))?.let {
            StandbyOptions(it.optBoolean("enabled"), it.controls("controls"), it.optBoolean("skipCharging", true))
        } ?: StandbyOptions()

        fun save(ctx: Context, options: StandbyOptions) = file(ctx).writeAtomic(
            JSONObject().put("enabled", options.enabled).put("controls", options.controls.json())
                .put("skipCharging", options.skipCharging).toString()
        )
    }
}

internal data class StandbyReport(val minutes: Long, val usedPercent: Int?, val note: String?) {
    companion object {
        fun load(ctx: Context): StandbyReport? = readJson(File(ctx.filesDir, "standby-last.json"))?.let {
            StandbyReport(it.optLong("minutes"), it.optInt("used", -1).takeIf { p -> p >= 0 },
                it.optString("note").takeIf { n -> n.isNotEmpty() })
        }

        fun batteryUsed(before: Int, after: Int, plugged: Boolean): Int? =
            if (!plugged && before in 0..100 && after in 0..before) before - after else null
    }
}

/** Screen edges run on the overlay worker. Keep a recovery record before every device change. */
internal class Standby(private val ctx: Context) {
    private val active = File(ctx.filesDir, "standby-active.json")
    private val power = ctx.getSystemService(PowerManager::class.java)
    private var lastRestoreAttempt: Long? = null
    private val boot get() = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun battery() = ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    fun sleep(docked: Boolean, permitted: Boolean) {
        if (!permitted || docked || power.isInteractive || !StandbyOptions.load(ctx).enabled) return
        FileGuard.locked(active) {
            if (active.exists() || power.isInteractive) return@locked
            val options = StandbyOptions.load(ctx)
            val plugged = Dock.plugged(ctx)
            if (!options.enabled || (plugged && options.skipCharging)) return@locked
            val others = if (options.controls.isEmpty()) false else AppConflicts.sleepManagerRunning(ctx)
            val changes = if (others == false) options.changes { it.read(ctx) } else emptySet()
            val note = when (others) {
                true -> "SleepManager is active. HandyTuner left system settings alone."
                null -> "HandyTuner couldn't check whether SleepManager is active."
                false -> null
            }
            val record = JSONObject().put("start", SystemClock.elapsedRealtime()).put("boot", boot)
                .put("battery", battery()).put("plugged", plugged).put("pending", JSONArray()).put("note", note)
            active.writeAtomic(record.toString())
            val pending = mutableSetOf<StandbyControl>()
            for (control in changes) {
                if (power.isInteractive || (options.skipCharging && Dock.plugged(ctx))) break
                pending += control
                record.put("pending", pending.json()).put("lastRequest", SystemClock.elapsedRealtime())
                active.writeAtomic(record.toString())
                if (!control.write(control.sleepValue)) record.put("note", "${control.title} change couldn't be confirmed.")
            }
            active.writeAtomic(record.toString())
        }
    }

    fun onPowerConnected() {
        if (!active.isFile) return
        FileGuard.locked(active) {
            val record = readJson(active)
            if (record != null && !record.has("minutes")) active.writeAtomic(record.put("plugged", true).toString())
        }
        if (StandbyOptions.load(ctx).skipCharging) restore(force = true)
    }

    fun pending(): Set<StandbyControl> = readJson(active)?.controls("pending").orEmpty()

    fun restore(force: Boolean = false) {
        if (!active.isFile || (!force && !power.isInteractive)) return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastRestoreAttempt?.let { now - it < 5_000 } == true) return
        FileGuard.locked(active) {
            val record = readJson(active) ?: return@locked
            val lastRequest = record.optLong("lastRequest", -1)
            val settling = boot == record.optInt("boot") && lastRequest >= 0 && now - lastRequest in 0L until 750L
            // Radio commands are asynchronous. Don't treat the old state as proof of restoration
            // immediately after the screen wakes. A forced cleanup queues the reverse command.
            if (settling && !force) return@locked
            lastRestoreAttempt = now
            val pending = record.controls("pending")
            val waiting = pending.filterTo(mutableSetOf()) { control ->
                val before = !control.sleepValue
                if (!settling && control.read(ctx) == before) false
                else {
                    control.write(before)
                    settling || control.read(ctx) != before
                }
            }
            if (!record.has("minutes") && boot == record.optInt("boot") && now >= record.optLong("start")) {
                val used = StandbyReport.batteryUsed(record.optInt("battery", -1), battery(),
                    record.optBoolean("plugged") || Dock.plugged(ctx))
                record.put("minutes", (now - record.optLong("start")) / 60_000).put("used", used)
            }
            record.put("pending", waiting.json())
            if (record.has("minutes")) File(ctx.filesDir, "standby-last.json").writeAtomic(record.toString())
            if (waiting.isEmpty()) active.delete() else active.writeAtomic(record.toString())
        }
    }
}

private fun readJson(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()

private fun JSONObject.controls(key: String): Set<StandbyControl> {
    val values = optJSONArray(key) ?: return emptySet()
    return StandbyControl.entries.filterTo(mutableSetOf()) { control ->
        (0 until values.length()).any { values.optString(it) == control.name }
    }
}

private fun Set<StandbyControl>.json() = JSONArray(map { it.name })
