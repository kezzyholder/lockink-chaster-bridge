package net.lockink.bridge.ble

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.lockink.bridge.config.Settings

/**
 * App-wide single pod connection, shared by the UI (connect indicator) and the
 * background sync. Keeping one connection avoids two GATT clients fighting over
 * the same device.
 *
 * Once connected it stays connected (with a periodic keep-alive so the pod
 * doesn't sleep) until [disconnect]. Opening resends the open command for a
 * hold window so the pod doesn't relock the instant it opens.
 */
object PodConnection {

    private const val TAG = "PodConnection"
    private const val KEEPALIVE_MS = 1_000L
    private const val RESEND_MS = 700L

    private var manager: PodBleManager? = null
    private val lock = Mutex()
    private val listeners = mutableSetOf<(Boolean) -> Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var keepAlive: Job? = null

    val isConnected: Boolean get() = manager?.isConnected == true

    fun addListener(l: (Boolean) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Boolean) -> Unit) { listeners.remove(l) }
    private fun notify(state: Boolean) {
        if (!state) keepAlive?.cancel()
        listeners.toList().forEach { it(state) }
    }

    private fun mgr(context: Context): PodBleManager =
        manager ?: PodBleManager(context.applicationContext).also {
            it.onConnectionChange = { state -> notify(state) }
            manager = it
        }

    private suspend fun ensureConnected(m: PodBleManager, settings: Settings): String {
        if (m.isConnected) return "Connected"
        if (!m.isBluetoothOn) return "Bluetooth is off"
        var mac = settings.podMac.ifBlank { null }
        if (mac == null) {
            mac = m.scanForPod()
            if (mac != null) settings.podMac = mac
        }
        if (mac == null) return "Pod not found (scan timed out)"
        if (!m.connect(mac)) { settings.podMac = ""; return "Could not connect to pod" }
        startKeepAlive()
        return "Connected"
    }

    /** Scan (if needed) + connect, keeping the connection open. Returns a status. */
    suspend fun connect(context: Context, settings: Settings): String = lock.withLock {
        ensureConnected(mgr(context), settings)
    }

    /**
     * Ensure connected, then hold the pod open for [Settings.holdOpenSec] seconds
     * by resending the open command. Stays connected afterwards.
     * Returns (status, battery%).
     */
    suspend fun open(context: Context, settings: Settings): Pair<String, Int?> = lock.withLock {
        val m = mgr(context)
        val status = ensureConnected(m, settings)
        if (!m.isConnected) return status to null

        val battery = m.readBattery()
        var any = false
        val holdMs = settings.holdOpenSec.coerceAtLeast(1) * 1000L
        val until = System.currentTimeMillis() + holdMs
        while (System.currentTimeMillis() < until) {
            if (m.open(settings.unlockVoltage)) any = true
            delay(RESEND_MS)
        }
        Log.i(TAG, "open held ${settings.holdOpenSec}s, anyWrite=$any battery=$battery")
        (if (any) "Opened (held ${settings.holdOpenSec}s)" else "Open command rejected") to battery
    }

    /** Disconnect after a short grace period (used by the bridge after relock). */
    fun disconnectAfter(seconds: Int) {
        scope.launch {
            delay(seconds.coerceAtLeast(0) * 1000L)
            disconnect()
        }
    }

    private fun startKeepAlive() {
        keepAlive?.cancel()
        keepAlive = scope.launch {
            // Ping right away — the pod sleeps within ~1–2s of silence — then keep
            // tapping it so the link stays up after a manual connect.
            while (isActive && manager?.isConnected == true) {
                manager?.ping()
                delay(KEEPALIVE_MS)
            }
        }
    }

    fun disconnect() {
        keepAlive?.cancel()
        manager?.disconnect()
    }
}
