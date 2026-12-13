// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import com.kei.pulse.root.ShizukuShell
import rikka.shizuku.Shizuku

@Composable
fun ButtonMappingPage(ctx: Context, label: (String) -> String, onSaved: () -> Unit) {
    var games by remember { mutableStateOf(GameStore.all(ctx)) }
    var editing by remember { mutableStateOf<String?>(null) }
    var returnTo by remember { mutableStateOf<String?>(null) }
    val returnFocus = remember { FocusRequester() }
    val editorFocus = remember { FocusRequester() }
    val open = openSub()
    val resume = (ctx as? MainActivity)?.resumes
    var running by remember(resume) { mutableStateOf(ShizukuShell.running()) }
    var ready by remember(resume) { mutableStateOf(ShizukuShell.ready()) }
    val supported = android.os.Build.MODEL.equals(About.TESTED_MODEL, ignoreCase = true)
    val grantsReady = remember(resume) { Grants.accessibilityGranted(ctx) && Grants.usageGranted(ctx) }

    DisposableEffect(resume) {
        val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> ready = ShizukuShell.ready() }
        val received = Shizuku.OnBinderReceivedListener { running = true; ready = ShizukuShell.ready() }
        val dead = Shizuku.OnBinderDeadListener { running = false; ready = false }
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        onDispose {
            Shizuku.removeRequestPermissionResultListener(permission)
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
        }
    }

    fun closeEditor(id: String) { returnTo = id; editing = null }
    BackHandler(enabled = editing != null) { editing?.let(::closeEditor) }
    LaunchedEffect(editing) {
        if (editing != null) editorFocus.requestFocus()
        else if (returnTo != null) returnFocus.requestFocus()
    }

    val id = editing
    if (id != null) {
        var buttons by remember(id) { mutableStateOf(games[id]?.buttons.orEmpty()) }
        ConsolePage {
            RowGroup(label(id)) {
                ActionRow("Save mapping", requester = editorFocus) {
                    GameStore.setButtons(ctx, id, buttons)
                    games = GameStore.all(ctx)
                    onSaved()
                    closeEditor(id)
                }
                OdinButton.entries.forEach { from ->
                    val options = listOf(from) + OdinButton.entries.filter { it != from }
                    ChoiceRow(from.label, options, options.indexOf(buttons[from] ?: from),
                        label = { if (it == from) "Default" else it.label }) { i ->
                        val to = options[i]
                        buttons = if (from == to) buttons - from else buttons + (from to to)
                    }
                }
                ActionRow("Restore defaults", enabled = buttons.isNotEmpty()) { buttons = emptyMap() }
            }
        }
        return
    }

    ConsolePage {
        when {
            !supported -> Note("Button mapping is available for the Odin 2 Portal.")
            !ready -> RowGroup {
                if (running) {
                    ActionRow("Allow Shizuku", hint = "Gives HandyTuner access to the built-in controller") {
                        ShizukuShell.requestPermission()
                    }
                } else {
                    NavRow("Set up Shizuku", hint = "Install or start Shizuku to apply button mappings") {
                        open("Shizuku", "Button mapping") { ShizukuPage(ctx) }
                    }
                }
            }
        }
        if (supported && !grantsReady) Note("Enable the HandyTuner overlay and Usage access in System → Permissions & apps.")
        RowGroup("Choose a game") {
            if (games.isEmpty()) Note("Add a game on the Games page first.")
            games.entries.sortedBy { label(it.key).lowercase() }.forEach { (game, settings) ->
                val count = settings.buttons.size
                ActionRow(label(game), value = if (count == 0) "Default" else "$count mapped",
                    requester = if (returnTo == game) returnFocus else null, enabled = supported) { editing = game }
            }
        }
    }
}
