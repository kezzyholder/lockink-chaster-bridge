package net.lockink.bridge.config

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Persistent settings, stored in EncryptedSharedPreferences so the Chaster
 * developer token never sits in plaintext on disk — and never in the repo.
 */
class Settings(context: Context) {

    private val prefs: SharedPreferences = run {
        val key = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "bridge_settings",
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    var chasterToken: String
        get() = prefs.getString(KEY_TOKEN, "") ?: ""
        set(v) = prefs.edit().putString(KEY_TOKEN, v.trim()).apply()

    /** Optional: explicit lock id. If blank, the first active lock is used. */
    var lockId: String
        get() = prefs.getString(KEY_LOCK_ID, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LOCK_ID, v.trim()).apply()

    /** Saved MAC of the pod once discovered, so we don't rescan every time. */
    var podMac: String
        get() = prefs.getString(KEY_POD_MAC, "") ?: ""
        set(v) = prefs.edit().putString(KEY_POD_MAC, v.trim()).apply()

    /** Unlock drive strength byte (see PodProtocol.openCommand). Default 0. */
    var unlockVoltage: Int
        get() = prefs.getInt(KEY_VOLTAGE, 0)
        set(v) = prefs.edit().putInt(KEY_VOLTAGE, v).apply()

    /** How often to poll Chaster, in seconds. */
    var pollIntervalSec: Int
        get() = prefs.getInt(KEY_POLL, 30)
        set(v) = prefs.edit().putInt(KEY_POLL, v.coerceAtLeast(10)).apply()

    val isConfigured: Boolean get() = chasterToken.isNotBlank()

    companion object {
        private const val KEY_TOKEN = "chaster_token"
        private const val KEY_LOCK_ID = "lock_id"
        private const val KEY_POD_MAC = "pod_mac"
        private const val KEY_VOLTAGE = "unlock_voltage"
        private const val KEY_POLL = "poll_interval_sec"
    }
}
