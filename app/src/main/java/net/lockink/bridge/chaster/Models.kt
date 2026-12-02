package net.lockink.bridge.chaster

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Chaster API models. Only the fields the bridge needs are declared; Moshi
 * ignores everything else, so the models stay robust if Chaster adds fields.
 *
 * NOTE: field names below were taken from Chaster's OpenAPI spec and public
 * docs. The two marked "verify" should be confirmed against a real response
 * (the app logs the raw lock JSON on first poll to make this easy). See
 * ChasterRepository for how they are used.
 */

@JsonClass(generateAdapter = true)
data class Lock(
    @Json(name = "_id") val id: String?,
    /** "locked", "unlocked", "deserted", "archived" ... */
    val status: String?,
    /** Whether the wearer is currently allowed to end the lock. (verify) */
    val isAllowedToUnlock: Boolean? = null,
    /** Active extensions on the lock, including the hygiene/temporary-opening one. */
    val extensions: List<LockExtension>? = null,
    /** Lock name. */
    val title: String? = null,
    /** ISO-8601 time the lock ends (null if hidden/indefinite). */
    val endDate: String? = null,
    val startDate: String? = null,
    /** Whether the wearer is allowed to see the remaining time. */
    val displayRemainingTime: Boolean? = null,
    /** The keyholder; null means a self-lock. */
    val keyholder: ChasterUser? = null,
    /** The wearer (the signed-in user, for this app). */
    val user: ChasterUser? = null,
) {
    val isLocked: Boolean get() = status.equals("locked", ignoreCase = true)
    val isUnlocked: Boolean
        get() = status.equals("unlocked", ignoreCase = true) ||
                status.equals("archived", ignoreCase = true)
}

@JsonClass(generateAdapter = true)
data class ChasterUser(
    @Json(name = "_id") val id: String? = null,
    val username: String? = null,
)

/** GET /auth/profile — the currently signed-in account. */
@JsonClass(generateAdapter = true)
data class ChasterProfile(
    @Json(name = "_id") val id: String? = null,
    val username: String? = null,
)

@JsonClass(generateAdapter = true)
data class LockExtension(
    val slug: String? = null,            // e.g. "temporary-opening"
    val mode: String? = null,
    /** Free-form per-extension state; parsed leniently. (verify shape) */
    val userData: Map<String, Any?>? = null,
)

/** One entry from POST /locks/{id}/history. */
@JsonClass(generateAdapter = true)
data class HistoryEntry(
    @Json(name = "_id") val id: String? = null,
    /** Action log type, e.g. "temporary_opening_opened", "unlocked", "locked". */
    val type: String? = null,
    val createdAt: String? = null,
)

@JsonClass(generateAdapter = true)
data class HistoryResponse(
    val results: List<HistoryEntry>? = null,
    val hasMore: Boolean? = null,
)

@JsonClass(generateAdapter = true)
data class HistoryRequest(
    val limit: Int = 20,
)
