// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StandbyAndConflictsTest {
    @Test fun standbyOnlyTakesOwnershipOfSelectedSettingsWithKnownOppositeValues() {
        val options = StandbyOptions(controls = StandbyControl.entries.toSet())
        assertEquals(setOf(StandbyControl.WIFI), options.changes {
            when (it) {
                StandbyControl.WIFI -> true
                StandbyControl.BLUETOOTH -> null
                StandbyControl.BATTERY_SAVER -> true
            }
        })
        assertEquals(emptySet<StandbyControl>(), StandbyOptions().changes { true })
    }

    @Test fun batteryReportRequiresAValidUnpluggedInterval() {
        assertEquals(3, StandbyReport.batteryUsed(83, 80, false))
        assertEquals(0, StandbyReport.batteryUsed(80, 80, false))
        assertNull(StandbyReport.batteryUsed(83, 80, true))
        assertNull(StandbyReport.batteryUsed(83, 85, false))
        assertNull(StandbyReport.batteryUsed(83, -1, false))
    }

    @Test fun sleepManagerNeedsAnExplicitInactiveResultBeforeStandbyCanTakeOver() {
        assertEquals(true, AppConflicts.sleepManagerStatus(
            " * ServiceRecord{8604ca u0 com.med.sleepmanager/.service.SleepManagerService}"
        ))
        assertEquals(false, AppConflicts.sleepManagerStatus("  (nothing)"))
        assertNull(AppConflicts.sleepManagerStatus("ACTIVITY MANAGER SERVICES (dumpsys activity services)"))
        assertNull(AppConflicts.sleepManagerStatus(null))
    }

    private val own = "com.electric.handytuner"
    private val overlay = "$own/.OverlayService"
    private val tools = AppConflicts.ODIN_TOOLS
    private val watcher = "$tools/.service.ForegroundAppWatcherService"

    @Test fun onlyTheOdinToolsGameWatcherIsRemovedInEitherComponentFormat() {
        val sameApp = "$tools/.service.AnotherService"
        val differentApp = "another.app/.Access"
        val full = "$tools/$tools.service.ForegroundAppWatcherService"
        assertEquals("$sameApp:$overlay:$differentApp", AppConflicts.withoutOdinToolsWatcher(
            "$sameApp:$full:$overlay:$watcher:$differentApp", own))
    }

    @Test fun watcherChangeRequiresHandyTunerAndShellSafeComponents() {
        assertNull(AppConflicts.withoutOdinToolsWatcher("$watcher:another.app/.Access", own))
        assertNull(AppConflicts.withoutOdinToolsWatcher("$overlay:$watcher:another.app/.Access;id", own))
        assertNull(AppConflicts.withoutOdinToolsWatcher("$overlay:another.app/.Access", own))
    }
}
