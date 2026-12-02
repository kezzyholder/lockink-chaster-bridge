package net.lockink.bridge.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import net.lockink.bridge.ble.PodProtocol.toHex

/**
 * Minimal Android BLE driver for the Lockink AA-A1002 pod.
 *
 * Usage (from a coroutine):
 *   val mgr = PodBleManager(context)
 *   val mac = mgr.scanForPod()          // find the pod by advertised name
 *   mgr.connect(mac)                     // connect + discover + enable notify
 *   mgr.open()                           // send the unlock command
 *   val pct = mgr.readBattery()          // optional
 *   mgr.disconnect()
 *
 * No pairing/bonding is used — matches the official app, which does a plain
 * connectGatt with no createBond().
 */
class PodBleManager(private val context: Context) {

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null

    private var connectDeferred: CompletableDeferred<Boolean>? = null
    private var batteryDeferred: CompletableDeferred<Int>? = null

    /** Notified when the pod connects (true) or disconnects (false). */
    var onConnectionChange: ((Boolean) -> Unit)? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    val isBluetoothOn: Boolean get() = adapter?.isEnabled == true

    // ---------------------------------------------------------------- scanning

    /**
     * Scans for a pod advertising a name beginning with [PodProtocol.DEVICE_NAME_PREFIX]
     * and returns its MAC address, or null on timeout.
     */
    @SuppressLint("MissingPermission")
    suspend fun scanForPod(timeoutMs: Long = 12_000): String? {
        if (!hasScanPermission() || adapter == null) return null
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<String?>()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name ?: result.scanRecord?.deviceName
                if (PodProtocol.matchesPodName(name)) {
                    Log.i(TAG, "Found pod $name @ ${result.device.address}")
                    if (!found.isCompleted) found.complete(result.device.address)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Scan failed: $errorCode")
                if (!found.isCompleted) found.complete(null)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            scanner.startScan(null, settings, cb)
            withTimeout(timeoutMs) { found.await() }
        } catch (e: TimeoutCancellationException) {
            null
        } finally {
            try { scanner.stopScan(cb) } catch (_: Exception) {}
        }
    }

    // -------------------------------------------------------------- connecting

    @SuppressLint("MissingPermission")
    suspend fun connect(mac: String, timeoutMs: Long = 15_000): Boolean {
        if (!hasConnectPermission() || adapter == null) return false
        val device: BluetoothDevice = adapter.getRemoteDevice(mac)
        val deferred = CompletableDeferred<Boolean>()
        connectDeferred = deferred

        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Connect timed out")
            disconnect()
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
        writeChar = null
        notifyChar = null
        if (isConnected) {
            isConnected = false
            onConnectionChange?.invoke(false)
        }
    }

    // ----------------------------------------------------------------- actions

    /**
     * Send the unlock/open command. We write BOTH plaintext open dialects so the
     * same code opens an oldest pod (`AA 01 01`) and a newer one (`AA 09 02`);
     * each pod actuates on the frame it understands and ignores the other.
     * Returns true if at least one write was dispatched.
     */
    @SuppressLint("MissingPermission")
    fun open(voltage: Int = 0): Boolean {
        var any = false
        for (frame in PodProtocol.openFrames(voltage)) {
            if (writeCommand(frame)) any = true
        }
        return any
    }

    /** Lightweight keep-alive write (battery request) to hold the link active. */
    @SuppressLint("MissingPermission")
    fun ping(): Boolean = writeCommand(PodProtocol.batteryCommandOld())

    /** Request battery level; suspends until the pod replies (or times out → null). */
    @SuppressLint("MissingPermission")
    suspend fun readBattery(timeoutMs: Long = 6_000): Int? {
        val deferred = CompletableDeferred<Int>()
        batteryDeferred = deferred
        var sent = false
        for (frame in PodProtocol.batteryFrames()) if (writeCommand(frame)) sent = true
        if (!sent) return null
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            null
        } finally {
            batteryDeferred = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCommand(bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val ch = writeChar ?: return false

        // Pick the write type the characteristic actually supports. These cheap
        // BLE modules often expose WRITE_NO_RESPONSE only, and a plain
        // write-with-response is rejected — which showed up as "open rejected".
        val props = ch.properties
        val hasWrite = props and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val hasWriteNoResp = props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val primaryType = when {
            hasWrite -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            hasWriteNoResp -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        Log.i(TAG, "write -> ${bytes.toHex()} (props=$props type=$primaryType)")

        if (doWrite(g, ch, bytes, primaryType)) return true

        // Fallback: try the other write type once.
        val altType = if (primaryType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        Log.i(TAG, "write retry with type=$altType")
        return doWrite(g, ch, bytes, altType)
    }

    @SuppressLint("MissingPermission")
    private fun doWrite(
        g: BluetoothGatt, ch: BluetoothGattCharacteristic, bytes: ByteArray, type: Int
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, bytes, type) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = type
            @Suppress("DEPRECATION")
            ch.value = bytes
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
    } catch (e: Exception) {
        Log.w(TAG, "write failed: ${e.message}")
        false
    }

    // --------------------------------------------------------------- callbacks

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "Connected, discovering services")
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "Disconnected (status=$status)")
                isConnected = false
                onConnectionChange?.invoke(false)
                connectDeferred?.let { if (!it.isCompleted) it.complete(false) }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            // Legacy profile (oldest + mid pods) first, then the newer 128-bit one.
            var service = g.getService(PodProtocol.SERVICE_UUID)
            if (service != null) {
                writeChar = service.getCharacteristic(PodProtocol.WRITE_UUID)
                notifyChar = service.getCharacteristic(PodProtocol.NOTIFY_UUID)
                Log.i(TAG, "Using legacy GATT profile")
            }
            if (writeChar == null || notifyChar == null) {
                service = g.getService(PodProtocol.SERVICE_UUID_NEW)
                if (service != null) {
                    writeChar = service.getCharacteristic(PodProtocol.WRITE_UUID_NEW)
                    notifyChar = service.getCharacteristic(PodProtocol.NOTIFY_UUID_NEW)
                    Log.i(TAG, "Using new-gen GATT profile")
                }
            }

            val ok = writeChar != null && notifyChar != null
            if (ok) {
                enableNotifications(g, notifyChar!!)
                isConnected = true
                onConnectionChange?.invoke(true)
            } else {
                Log.w(TAG, "Pod GATT profile not found (service/chars missing)")
            }
            connectDeferred?.let { if (!it.isCompleted) it.complete(ok) }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray
        ) = handleNotify(value)

        @Deprecated("Deprecated for Android 13+, kept for older devices")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            handleNotify(ch.value ?: return)
        }
    }

    private fun handleNotify(value: ByteArray) {
        Log.i(TAG, "notify <- ${value.toHex()}")
        PodProtocol.parseBattery(value)?.let { pct ->
            batteryDeferred?.let { if (!it.isCompleted) it.complete(pct) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(PodProtocol.CCCD_UUID) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
    }

    // -------------------------------------------------------------- permissions

    private fun hasScanPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            granted(Manifest.permission.BLUETOOTH_SCAN)
        else granted(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            granted(Manifest.permission.BLUETOOTH_CONNECT)
        else true

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    companion object { private const val TAG = "PodBleManager" }
}
