// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import com.kei.pulse.root.ShizukuShell
import rikka.shizuku.Shizuku
import kotlin.system.exitProcess

/** Owned by the overlay worker. The helper only holds the controller while the watcher renews its lease. */
internal class OdinMappingLink(ctx: Context, private val worker: Handler) {
    private val args = Shizuku.UserServiceArgs(ComponentName(ctx, OdinMappingService::class.java))
        .processNameSuffix("controller").tag("odin-button-mapping").version(1).daemon(false)
    private var service: IOdinMapping? = null
    private var bindingAt = -BIND_RETRY_MS
    private var bindings = emptyMap<OdinButton, OdinButton>()
    private var lastRefresh = 0L
    private var closed = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            worker.post {
                if (!closed) {
                    service = IOdinMapping.Stub.asInterface(binder)
                    if (SystemClock.elapsedRealtime() - lastRefresh < LEASE_MS) send()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) { worker.post { service = null } }
    }

    fun refresh(next: Map<OdinButton, OdinButton>) {
        if (closed || bindings.isEmpty() && next.isEmpty()) return
        val permitted = next.isNotEmpty() && ShizukuShell.ready()
        bindings = if (permitted) next else emptyMap()
        lastRefresh = SystemClock.elapsedRealtime()
        if (service != null) send()
        if (service == null && permitted && lastRefresh - bindingAt >= BIND_RETRY_MS) {
            bindingAt = lastRefresh
            runCatching { Shizuku.bindUserService(args, connection) }
                .onFailure { Log.w(TAG, "Could not start controller mapping", it) }
        }
    }

    private fun send() {
        val remote = service ?: return
        val pairs = IntArray(bindings.size * 2)
        bindings.entries.forEachIndexed { i, (from, to) ->
            pairs[i * 2] = from.code
            pairs[i * 2 + 1] = to.code
        }
        runCatching { remote.setMapping(pairs) }.onFailure { service = null }
    }

    fun close() {
        refresh(emptyMap())
        closed = true
        if (bindingAt >= 0) {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }

    companion object {
        const val LEASE_MS = 8_000L
        private const val BIND_RETRY_MS = 5_000L
        private const val TAG = "HandyTuner"
    }
}

/** Shizuku loads this Binder in its shell process, where Android permits access to evdev and uinput. */
@Keep
class OdinMappingService : IOdinMapping.Stub() {
    private val handler = Handler(HandlerThread("Odin controller").apply { start() }.looper)
    private val loaded = runCatching { System.loadLibrary("odin_mapping") }.onFailure {
        Log.e("HandyTuner", "Could not load Odin controller mapping", it)
    }.isSuccess
    private var bindings = IntArray(0)
    private var expires = 0L
    private var device = 0L
    private var nextOpen = 0L

    private val pump = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (bindings.isEmpty() || now >= expires) {
                stop()
                return
            }
            if (device == 0L && now >= nextOpen) {
                device = openController()
                nextOpen = now + 1_000
            }
            if (device != 0L && !forwardEvents(device, bindings)) stop()
            handler.postDelayed(this, if (device != 0L) 0 else 200L)
        }
    }

    override fun setMapping(pairs: IntArray) {
        if (!loaded || pairs.size % 2 != 0 || pairs.size > OdinButton.entries.size * 2) return
        val codes = OdinButton.entries.map { it.code }.toSet()
        if (pairs.any { it !in codes }) return
        handler.post {
            bindings = pairs
            expires = SystemClock.elapsedRealtime() + OdinMappingLink.LEASE_MS
            handler.removeCallbacks(pump)
            if (pairs.isEmpty()) stop() else handler.post(pump)
        }
    }

    private fun stop() {
        if (device != 0L) closeController(device)
        device = 0L
    }

    override fun destroy() { exitProcess(0) }

    private external fun openController(): Long
    private external fun forwardEvents(device: Long, bindings: IntArray): Boolean
    private external fun closeController(device: Long)
}
