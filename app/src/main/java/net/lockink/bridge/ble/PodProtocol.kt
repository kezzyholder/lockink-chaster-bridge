package net.lockink.bridge.ble

import java.util.UUID

/**
 * Lockink key-pod BLE protocol, reverse-engineered from the official app
 * (package com.weather.life, APK app-1117.apk).
 *
 * Supports both keypod generations:
 *
 *  - **Legacy / oldest family** (e.g. AA-A1002, the target pod): legacy GATT
 *    profile (0x8ac0). Oldest frames are `AA 01 01 <voltage>` to open.
 *  - **Mid / newer family** (other AA-A10xx, incl. the AES "new-gen" AA_A1013):
 *    the *open* action is still a PLAINTEXT frame `AA 09 02 … FF`. The newest
 *    model additionally exposes a custom 128-bit GATT profile (8653…) and an
 *    AES channel for battery/e-stim, but opening the lock does not need it.
 *
 * Because we can't always tell oldest-vs-mid apart from the GATT table alone,
 * [openFrames] returns BOTH plaintext open dialects; a given pod actuates on the
 * one its firmware understands and ignores the other (different opcode/length),
 * so this never causes a double physical unlock.
 *
 * See /protocol/lockink-ble-protocol.md for the full write-up.
 */
object PodProtocol {

    /** Advertised BLE name of the target pod. The app knows names AA-A1001..AA-A1017. */
    const val DEVICE_NAME = "AA-A1002"

    /** Any pod in this family advertises a name beginning with this (dash form). */
    const val DEVICE_NAME_PREFIX = "AA-A10"

    /** True if [name] looks like a Lockink keypod (handles the AA_A1013 underscore). */
    fun matchesPodName(name: String?): Boolean {
        if (name == null) return false
        val n = name.uppercase().replace('_', '-')
        return n.startsWith(DEVICE_NAME_PREFIX)
    }

    // ---- Legacy GATT profile (0x8ac0 family) used by the oldest + mid pods ----
    val SERVICE_UUID: UUID = UUID.fromString("00008ac0-0000-1000-8000-00805f9b34fb")
    val WRITE_UUID: UUID = UUID.fromString("00008ac1-0000-1000-8000-00805f9b34fb")
    val NOTIFY_UUID: UUID = UUID.fromString("00008ac2-0000-1000-8000-00805f9b34fb")

    // ---- Newer GATT profile (custom 128-bit UUIDs) used by the newest pod ----
    val SERVICE_UUID_NEW: UUID = UUID.fromString("8653000a-43e6-47b7-9cb0-5fc21d4ae340")
    val NOTIFY_UUID_NEW: UUID = UUID.fromString("8653000b-43e6-47b7-9cb0-5fc21d4ae340")
    val WRITE_UUID_NEW: UUID = UUID.fromString("8653000c-43e6-47b7-9cb0-5fc21d4ae340")

    /** Standard Client Characteristic Config Descriptor, to enable notifications. */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val HEADER: Byte = 0xAA.toByte()

    // Oldest ("setActionData") method bytes.
    private val METHOD_LOCK_OLD: Byte = 0x01            // lock/unlock command id
    private val METHOD_CHECK_BATTERY_OLD: Byte = 0x03
    private val STATE_UNLOCK: Byte = 0x01               // state byte: 1 = release latch

    // Mid/new ("setAction") method bytes and framing (AA 09 <method> ... FF).
    private val LEN_MID: Byte = 0x09
    private val METHOD_OPEN_MID: Byte = 0x02            // open/release
    private val METHOD_CHECK_BATTERY_MID: Byte = 0x05
    private val TRAILER: Byte = 0xFF.toByte()

    /**
     * Oldest-family open frame: `AA 01 01 <voltage>`.
     * @param voltage release drive strength (0 = plain manual unlock).
     */
    fun openCommandOld(voltage: Int = 0): ByteArray =
        byteArrayOf(HEADER, METHOD_LOCK_OLD, STATE_UNLOCK, (voltage and 0xFF).toByte())

    /** Mid/new-family open frame (plaintext): `AA 09 02 00 00 00 00 00 00 FF`. */
    fun openCommandMid(): ByteArray =
        byteArrayOf(HEADER, LEN_MID, METHOD_OPEN_MID, 0, 0, 0, 0, 0, 0, TRAILER)

    /**
     * Every plaintext open dialect, to send on an unlock. A pod honors the frame
     * its firmware recognizes and drops the other, so there is no double unlock.
     */
    fun openFrames(voltage: Int = 0): List<ByteArray> =
        listOf(openCommandOld(voltage), openCommandMid())

    /** Oldest-family battery request. Reply: `AA 03 <level>`. */
    fun batteryCommandOld(): ByteArray = byteArrayOf(HEADER, METHOD_CHECK_BATTERY_OLD)

    /** Mid/new-family battery request: `AA 09 05 00 00 00 00 00 00 FF`. */
    fun batteryCommandMid(): ByteArray =
        byteArrayOf(HEADER, LEN_MID, METHOD_CHECK_BATTERY_MID, 0, 0, 0, 0, 0, 0, TRAILER)

    /** Battery requests for both families (used by keep-alive / battery read). */
    fun batteryFrames(): List<ByteArray> = listOf(batteryCommandOld(), batteryCommandMid())

    /**
     * Parse a notify payload into a battery percentage (0..100), or null.
     * Oldest reply: `AA 03 <level>` (level at [2]).
     * Mid/new reply: `AA .. 05 <level> ..` (marker 5 at [2], level at [3]).
     */
    fun parseBattery(data: ByteArray): Int? {
        if (data.size >= 3 && data[1] == METHOD_CHECK_BATTERY_OLD) {
            return (data[2].toInt() and 0xFF).coerceIn(0, 100)
        }
        if (data.size >= 4 && data[2] == METHOD_CHECK_BATTERY_MID) {
            return (data[3].toInt() and 0xFF).coerceIn(0, 100)
        }
        return null
    }

    fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }
}
