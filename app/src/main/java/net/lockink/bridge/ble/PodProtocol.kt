package net.lockink.bridge.ble

import java.util.UUID

/**
 * Lockink key-pod BLE protocol, reverse-engineered from the official app
 * (package com.weather.life, APK app-1117.apk).
 *
 * This targets the AA-A1002 device family (the pod Evan owns), which uses the
 * oldest "legacy" profile with PLAINTEXT frames — no AES, no session token, no
 * pairing/PIN. See /protocol/lockink-ble-protocol.md for the full write-up.
 *
 * Frame format (legacy / setActionData):   0xAA <method> [args...]
 *   - Unlock / open :  AA 01 01 <voltage>      (method 1 = LOCK_OLD, state 1 = unlock)
 *   - Battery read  :  AA 03                    -> notify replies AA 03 <level 0..100>
 *   - Lock          :  (none — closing the pod is mechanical)
 *
 * Writes go to the WRITE characteristic with response; replies arrive on NOTIFY.
 */
object PodProtocol {

    /** Advertised BLE name of Evan's pod. The app knows names AA-A1001..AA-A1017. */
    const val DEVICE_NAME = "AA-A1002"

    /** Any pod in this family advertises a name beginning with this. */
    const val DEVICE_NAME_PREFIX = "AA-A10"

    // ---- Legacy GATT profile (0x8ac0 family) used by AA-A1002 ----
    val SERVICE_UUID: UUID = UUID.fromString("00008ac0-0000-1000-8000-00805f9b34fb")
    val WRITE_UUID: UUID = UUID.fromString("00008ac1-0000-1000-8000-00805f9b34fb")
    val NOTIFY_UUID: UUID = UUID.fromString("00008ac2-0000-1000-8000-00805f9b34fb")

    /** Standard Client Characteristic Config Descriptor, to enable notifications. */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val HEADER = 0xAA.toByte()
    private const val METHOD_LOCK_OLD = 0x01.toByte()        // lock/unlock command id
    private const val METHOD_CHECK_BATTERY_OLD = 0x03.toByte()

    private const val STATE_UNLOCK = 0x01.toByte()           // state byte: 1 = release latch

    /**
     * Build the unlock/open command.
     * @param voltage release drive strength. The official app uses 0 for a plain
     *   manual unlock, or a configured "unlock voltage" for timed releases. If 0
     *   doesn't physically pop the pod, try a small value (confirm against the
     *   real device — this is the one byte static analysis couldn't pin down).
     */
    fun openCommand(voltage: Int = 0): ByteArray =
        byteArrayOf(HEADER, METHOD_LOCK_OLD, STATE_UNLOCK, (voltage and 0xFF).toByte())

    /** Build the battery-status request. Reply: AA 03 <level>. */
    fun batteryCommand(): ByteArray =
        byteArrayOf(HEADER, METHOD_CHECK_BATTERY_OLD)

    /**
     * Parse a notify payload. Returns battery percentage (0..100) if this is a
     * battery reply (AA 03 <level>), else null.
     */
    fun parseBattery(data: ByteArray): Int? {
        // App logic for DEVICE_NAME_TWO: bArr[1] == 3 -> battery in bArr[2].
        if (data.size >= 3 && data[1] == METHOD_CHECK_BATTERY_OLD) {
            val level = data[2].toInt() and 0xFF
            return level.coerceIn(0, 100)
        }
        return null
    }

    fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }
}
