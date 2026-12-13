// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object AppConflicts {
    const val ODIN_TOOLS = "de.langerhans.odintools"
    const val SLEEP_MANAGER = "com.med.sleepmanager"
    const val STANDALONE_PULSE = "com.kei.pulse"
    private const val WATCHER = ".service.ForegroundAppWatcherService"
    private val component = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.]+")

    data class Status(
        val handyTuner: Boolean,
        val odinTools: Boolean,
        val odinToolsWatcher: Boolean,
        val odinAssistantWatcher: Boolean,
        val sleepManager: Boolean,
        val sleepManagerRunning: Boolean?,
        val standalonePulse: Boolean,
    )

    fun status(ctx: Context): Status {
        val entries = accessibility(ctx).split(':')
        val sleepManager = installed(ctx, SLEEP_MANAGER)
        return Status(
            entries.any { Grants.serviceMatches(it, ctx.packageName, Grants.A11Y_SERVICE) },
            installed(ctx, ODIN_TOOLS),
            entries.any(::odinToolsWatcher),
            entries.any { it.substringBefore('/') == Grants.ODIN_ASSISTANT },
            sleepManager,
            if (sleepManager) sleepManagerRunning(ctx) else false,
            installed(ctx, STANDALONE_PULSE),
        )
    }

    private fun accessibility(ctx: Context) =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()

    private fun installed(ctx: Context, pkg: String) =
        runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    private fun odinToolsWatcher(entry: String) = Grants.serviceMatches(entry, ODIN_TOOLS, WATCHER)

    fun withoutOdinToolsWatcher(raw: String, ownPackage: String): String? {
        val entries = raw.split(':').filter { it.isNotEmpty() }
        val remaining = entries.filterNot(::odinToolsWatcher)
        if (entries.size == remaining.size || remaining.any { !component.matches(it) } ||
            remaining.none { Grants.serviceMatches(it, ownPackage, Grants.A11Y_SERVICE) }) return null
        return remaining.joinToString(":")
    }

    fun disableOdinToolsWatcher(ctx: Context): Boolean {
        val remaining = withoutOdinToolsWatcher(accessibility(ctx), ctx.packageName) ?: return false
        return PServer.ok("settings put secure enabled_accessibility_services $remaining") &&
            accessibility(ctx).split(':').none(::odinToolsWatcher)
    }

    fun sleepManagerRunning(ctx: Context): Boolean? {
        if (!installed(ctx, SLEEP_MANAGER)) return false
        val summary = PServer.run(
            "dumpsys activity services $SLEEP_MANAGER/.service.SleepManagerService | grep -m 1 -E \"ServiceRecord|[(]nothing[)]\""
        )
        return sleepManagerStatus(summary)
    }

    fun sleepManagerStatus(summary: String?): Boolean? = when {
        summary?.contains("ServiceRecord{") == true && summary.contains("SleepManagerService") -> true
        summary?.trim() == "(nothing)" -> false
        else -> null
    }

    data class ProfileCheck(val game: String, val preset: String, val checkedAt: Long, val findings: List<String>)

    fun saveCheck(ctx: Context, check: ProfileCheck) {
        checkFile(ctx).writeAtomic(JSONObject().put("game", check.game).put("preset", check.preset)
            .put("time", check.checkedAt).put("findings", JSONArray(check.findings)).toString())
    }

    fun loadCheck(ctx: Context): ProfileCheck? = runCatching {
        val json = JSONObject(checkFile(ctx).readText())
        val findings = json.getJSONArray("findings")
        ProfileCheck(json.getString("game"), json.getString("preset"), json.getLong("time"),
            List(findings.length()) { findings.getString(it) })
    }.getOrNull()

    private fun checkFile(ctx: Context) = File(ctx.filesDir, "app-conflicts-profile.json")
}
