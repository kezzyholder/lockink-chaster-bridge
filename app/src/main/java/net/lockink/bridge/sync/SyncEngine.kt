package net.lockink.bridge.sync

import android.content.Context
import android.util.Log
import kotlinx.coroutines.delay
import net.lockink.bridge.ble.PodBleManager
import net.lockink.bridge.chaster.ChasterApi
import net.lockink.bridge.chaster.ChasterRepository
import net.lockink.bridge.config.Settings

/**
 * The core loop: poll Chaster, and whenever the lock transitions into a state
 * where the pod should be OPEN (session unlocked, or a hygiene opening starts),
 * connect to the pod over BLE and send the open command.
 *
 * The pod has no "lock" command — closing is mechanical — so the engine only
 * ever *opens*. It tracks the last intent so it opens once per transition, not
 * repeatedly on every poll.
 */
class SyncEngine(
    private val context: Context,
    private val settings: Settings,
    private val repo: ChasterRepository = ChasterRepository(ChasterApi.create(settings)),
    private val onStatus: (Status) -> Unit = {},
) {
    data class Status(
        val connectedToChaster: Boolean,
        val lockStatus: String?,
        val hygieneOpen: Boolean,
        val lastPodAction: String?,
        val battery: Int?,
        val error: String?,
    )

    private var lastShouldBeOpen: Boolean? = null
    private var firstPoll = true

    suspend fun runForever() {
        while (true) {
            val interval = settings.pollIntervalSec.toLong().coerceAtLeast(10)
            try {
                pollOnce()
            } catch (e: Exception) {
                Log.e(TAG, "poll error", e)
                onStatus(Status(false, null, false, null, null, e.message))
            }
            delay(interval * 1000)
        }
    }

    suspend fun pollOnce() {
        if (!settings.isLoggedIn && settings.chasterToken.isBlank()) {
            onStatus(Status(false, null, false, null, null, "Not signed in to Chaster"))
            return
        }

        val lockId = repo.resolveLockId(settings.lockId.ifBlank { null })
        if (lockId == null) {
            onStatus(Status(false, null, false, null, null, "No lock found (session expired?)"))
            return
        }
        if (settings.lockId.isBlank()) settings.lockId = lockId

        val intent = repo.fetchIntent(lockId, logRaw = firstPoll)
        firstPoll = false
        if (intent == null) {
            onStatus(Status(false, null, false, null, null, "Chaster request failed"))
            return
        }

        var podAction: String? = null
        var battery: Int? = null

        val wasOpen = lastShouldBeOpen
        if (intent.shouldBeOpen && wasOpen != true) {
            // Transition into "should be open" -> actuate the pod.
            val result = openPod()
            podAction = result.first
            battery = result.second
        }
        lastShouldBeOpen = intent.shouldBeOpen

        onStatus(
            Status(
                connectedToChaster = true,
                lockStatus = intent.lockStatus,
                hygieneOpen = intent.hygieneOpen,
                lastPodAction = podAction,
                battery = battery,
                error = null,
            )
        )
    }

    /** Connect to the pod and send the open command. Returns (actionText, battery%). */
    private suspend fun openPod(): Pair<String, Int?> {
        val ble = PodBleManager(context)
        if (!ble.isBluetoothOn) return "Bluetooth is off — could not open" to null

        var mac = settings.podMac.ifBlank { null }
        if (mac == null) {
            mac = ble.scanForPod()
            if (mac != null) settings.podMac = mac
        }
        if (mac == null) return "Pod not found (scan timed out)" to null

        val connected = ble.connect(mac)
        if (!connected) {
            // MAC may have changed; clear it so next time we rescan.
            settings.podMac = ""
            return "Could not connect to pod" to null
        }

        return try {
            val battery = ble.readBattery()
            val sent = ble.open(settings.unlockVoltage)
            Log.i(TAG, "Pod open sent=$sent battery=$battery")
            (if (sent) "Opened pod" else "Open command rejected") to battery
        } finally {
            ble.disconnect()
        }
    }

    /** Force an open regardless of Chaster state (manual button / hygiene test). */
    suspend fun manualOpen(): String = openPod().first

    companion object { private const val TAG = "SyncEngine" }
}
