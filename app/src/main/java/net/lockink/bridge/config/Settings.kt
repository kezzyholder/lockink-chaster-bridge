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

    // ---- OAuth session (primary sign-in) ----
    var accessToken: String
        get() = prefs.getString(KEY_ACCESS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_ACCESS, v.trim()).apply()

    var refreshToken: String
        get() = prefs.getString(KEY_REFRESH, "") ?: ""
        set(v) = prefs.edit().putString(KEY_REFRESH, v.trim()).apply()

    /** Absolute epoch-ms when the access token stops being valid. */
    var accessExpiresAt: Long
        get() = prefs.getLong(KEY_EXPIRES, 0L)
        set(v) = prefs.edit().putLong(KEY_EXPIRES, v).apply()

    /** Transient OAuth state value, checked when the redirect comes back. */
    var oauthState: String
        get() = prefs.getString(KEY_STATE, "") ?: ""
        set(v) = prefs.edit().putString(KEY_STATE, v).apply()

    /** Transient PKCE code verifier, created at login and used at token exchange. */
    var codeVerifier: String
        get() = prefs.getString(KEY_VERIFIER, "") ?: ""
        set(v) = prefs.edit().putString(KEY_VERIFIER, v).apply()

    /** Optional manual developer token (advanced fallback / testing). */
    var chasterToken: String
        get() = prefs.getString(KEY_TOKEN, "") ?: ""
        set(v) = prefs.edit().putString(KEY_TOKEN, v.trim()).apply()

    val isLoggedIn: Boolean get() = accessToken.isNotBlank() || refreshToken.isNotBlank()

    fun clearSession() {
        prefs.edit()
            .remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES)
            .remove(KEY_STATE).remove(KEY_VERIFIER).remove(KEY_TOKEN)
            .apply()
    }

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

    /** How long to hold the pod open (resend the open command) before it relocks. */
    var holdOpenSec: Int
        get() = prefs.getInt(KEY_HOLD, 10)
        set(v) = prefs.edit().putInt(KEY_HOLD, v.coerceIn(1, 60)).apply()

    val isConfigured: Boolean get() = isLoggedIn || chasterToken.isNotBlank()

    companion object {
        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_EXPIRES = "access_expires_at"
        private const val KEY_STATE = "oauth_state"
        private const val KEY_VERIFIER = "pkce_verifier"
        private const val KEY_TOKEN = "chaster_token"
        private const val KEY_LOCK_ID = "lock_id"
        private const val KEY_POD_MAC = "pod_mac"
        private const val KEY_VOLTAGE = "unlock_voltage"
        private const val KEY_POLL = "poll_interval_sec"
        private const val KEY_HOLD = "hold_open_sec"
    }
}
