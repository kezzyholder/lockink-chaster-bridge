package net.lockink.bridge.ble

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.lockink.bridge.config.Settings

/**
 * App-wide single pod connection, shared by the UI (connect indicator) and the
 * background sync. Keeping one connection avoids two GATT clients fighting over
 * the same device. Stays connected until [disconnect] is called.
 */
object PodConnection {

    private var manager: PodBleManager? = null
    private val lock = Mutex()
    private val listeners = mutableSetOf<(Boolean) -> Unit>()

    val isConnected: Boolean get() = manager?.isConnected == true

    fun addListener(l: (Boolean) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Boolean) -> Unit) { listeners.remove(l) }
    private fun notify(state: Boolean) = listeners.toList().forEach { it(state) }

    private fun mgr(context: Context): PodBleManager =
        manager ?: PodBleManager(context.applicationContext).also {
            it.onConnectionChange = { state -> notify(state) }
            manager = it
        }

    /** Scan (if needed) + connect, keeping the connection open. Returns a status. */
    suspend fun connect(context: Context, settings: Settings): String = lock.withLock {
        val m = mgr(context)
        if (m.isConnected) return "Already connected"
        if (!m.isBluetoothOn) return "Bluetooth is off"

        var mac = settings.podMac.ifBlank { null }
        if (mac == null) {
            mac = m.scanForPod()
            if (mac != null) settings.podMac = mac
        }
        if (mac == null) return "Pod not found (scan timed out)"

        val ok = m.connect(mac)
        if (!ok) { settings.podMac = ""; return "Could not connect to pod" }
        return "Connected"
    }

    /** Ensure connected, then send the open command. Returns a status + battery. */
    suspend fun open(context: Context, settings: Settings): Pair<String, Int?> = lock.withLock {
        val m = mgr(context)
        if (!m.isConnected) {
            if (!m.isBluetoothOn) return "Bluetooth is off" to null
            var mac = settings.podMac.ifBlank { null } ?: m.scanForPod()?.also { settings.podMac = it }
            if (mac == null) return "Pod not found" to null
            if (!m.connect(mac)) { settings.podMac = ""; return "Could not connect to pod" to null }
        }
        val battery = m.readBattery()
        val sent = m.open(settings.unlockVoltage)
        return (if (sent) "Opened pod" else "Open command rejected") to battery
    }

    fun disconnect() {
        manager?.disconnect()
    }
}
