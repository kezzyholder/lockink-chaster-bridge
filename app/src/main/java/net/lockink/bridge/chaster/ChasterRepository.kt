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
 */
class ChasterRepository(
    private val api: ChasterApi = ChasterApi.create(),
) {
    data class PodIntent(
        val shouldBeOpen: Boolean,
        val lockStatus: String?,
        val hygieneOpen: Boolean,
        val batteryHintEvents: List<String> = emptyList(),
    )

    /** Hygiene-opening action-log types (from Chaster docs / action-logs). */
    private val openEvents = setOf("temporary_opening_opened")
    private val resumeEvents = setOf("temporary_opening_locked", "temporary_opening_locked_late")

    suspend fun resolveLockId(token: String, configuredId: String?): String? {
        if (!configuredId.isNullOrBlank()) return configuredId
        // Fall back to the user's first active lock.
        return try {
            api.getLocks(ChasterApi.bearer(token)).firstOrNull()?.id
        } catch (e: Exception) {
            Log.w(TAG, "getLocks failed: ${e.message}")
            null
        }
    }

    suspend fun fetchIntent(token: String, lockId: String, logRaw: Boolean = false): PodIntent? {
        val auth = ChasterApi.bearer(token)
        val lock = try {
            api.getLock(auth, lockId)
        } catch (e: Exception) {
            Log.w(TAG, "getLock failed: ${e.message}")
            return null
        }
        if (logRaw) Log.i(TAG, "lock status=${lock.status} extensions=${lock.extensions}")

        val hygieneOpen = detectHygieneOpen(auth, lockId, lock)
        val shouldBeOpen = lock.isUnlocked || hygieneOpen
        return PodIntent(
            shouldBeOpen = shouldBeOpen,
            lockStatus = lock.status,
            hygieneOpen = hygieneOpen,
        )
    }

    /**
     * Determine whether a hygiene (temporary) opening is currently active.
     * Primary signal: the temporary-opening extension's state on the lock.
     * Fallback: the most recent temporary-opening event in history is an "open"
     * with no matching "resume" after it.
     */
    private suspend fun detectHygieneOpen(auth: String, lockId: String, lock: Lock): Boolean {
        // 1) Extension state, if present and understood.
        lock.extensions?.firstOrNull { it.slug?.contains("temporary", true) == true }
            ?.userData?.let { data ->
                (data["isOpen"] as? Boolean)?.let { return it }
                (data["opened"] as? Boolean)?.let { return it }
            }

        // 2) History fallback.
        return try {
            val history = api.getHistory(auth, lockId).results.orEmpty()
            // results are newest-first; find the latest temporary-opening event.
            val latest = history.firstOrNull {
                it.type in openEvents || it.type in resumeEvents
            }
            latest?.type in openEvents
        } catch (e: Exception) {
            Log.w(TAG, "getHistory failed: ${e.message}")
            false
        }
    }

    companion object { private const val TAG = "ChasterRepo" }
}
