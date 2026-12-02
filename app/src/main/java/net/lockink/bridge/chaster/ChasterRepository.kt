package net.lockink.bridge.chaster

import android.util.Log

/**
 * Thin wrapper over [ChasterApi] that turns the raw lock + history into the one
 * question the bridge cares about: should the pod be OPEN right now?
 *
 * Desired pod state = OPEN when either
 *   - the lock is unlocked/archived (the session ended), or
 *   - a hygiene / temporary opening is currently active.
 * Otherwise CLOSED (which for this pod means "do nothing" — closing is manual).
 *
 * Auth is handled by the [ChasterApi] interceptor, so no token is passed here.
 */
class ChasterRepository(private val api: ChasterApi) {

    data class PodIntent(
        val shouldBeOpen: Boolean,
        val lockStatus: String?,
        val hygieneOpen: Boolean,
    )

    /** Hygiene-opening action-log types (from Chaster docs / action-logs). */
    private val openEvents = setOf("temporary_opening_opened")
    private val resumeEvents = setOf("temporary_opening_locked", "temporary_opening_locked_late")

    suspend fun resolveLockId(configuredId: String?): String? {
        if (!configuredId.isNullOrBlank()) return configuredId
        return try {
            api.getLocks().firstOrNull()?.id
        } catch (e: Exception) {
            Log.w(TAG, "getLocks failed: ${e.message}")
            null
        }
    }

    suspend fun fetchIntent(lockId: String, logRaw: Boolean = false): PodIntent? {
        val lock = try {
            api.getLock(lockId)
        } catch (e: Exception) {
            Log.w(TAG, "getLock failed: ${e.message}")
            return null
        }
        if (logRaw) Log.i(TAG, "lock status=${lock.status} extensions=${lock.extensions}")

        val hygieneOpen = detectHygieneOpen(lockId, lock)
        return PodIntent(
            shouldBeOpen = lock.isUnlocked || hygieneOpen,
            lockStatus = lock.status,
            hygieneOpen = hygieneOpen,
        )
    }

    /**
     * Whether a hygiene (temporary) opening is currently active.
     * Primary: the temporary-opening extension's state. Fallback: the most recent
     * temporary-opening event in history is an "open" with no later "resume".
     */
    private suspend fun detectHygieneOpen(lockId: String, lock: Lock): Boolean {
        lock.extensions?.firstOrNull { it.slug?.contains("temporary", true) == true }
            ?.userData?.let { data ->
                (data["isOpen"] as? Boolean)?.let { return it }
                (data["opened"] as? Boolean)?.let { return it }
            }

        return try {
            val history = api.getHistory(lockId).results.orEmpty()
            val latest = history.firstOrNull { it.type in openEvents || it.type in resumeEvents }
            latest?.type in openEvents
        } catch (e: Exception) {
            Log.w(TAG, "getHistory failed: ${e.message}")
            false
        }
    }

    companion object { private const val TAG = "ChasterRepo" }
}
