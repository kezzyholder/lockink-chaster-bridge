package net.lockink.bridge.oauth

import android.net.Uri
import android.util.Log
import net.lockink.bridge.BuildConfig
import net.lockink.bridge.config.Settings
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom

/**
 * Chaster OAuth 2 (Keycloak) authorization-code flow for a mobile app.
 *
 * Authorize: https://sso.chaster.app/auth/realms/app/protocol/openid-connect/auth
 * Token:     https://sso.chaster.app/auth/realms/app/protocol/openid-connect/token
 *
 * The client id/secret are shipped in the app (BuildConfig). `offline_access` is
 * requested so the refresh token is long-lived, which keeps the background bridge
 * signed in without frequent re-login.
 */
object ChasterOAuth {

    private const val TAG = "ChasterOAuth"
    private const val AUTH_URL = "https://sso.chaster.app/auth/realms/app/protocol/openid-connect/auth"
    private const val TOKEN_URL = "https://sso.chaster.app/auth/realms/app/protocol/openid-connect/token"
    private const val SCOPES = "openid profile locks:read offline_access"

    private val http = OkHttpClient()

    val clientId: String get() = BuildConfig.CHASTER_CLIENT_ID
    private val clientSecret: String get() = BuildConfig.CHASTER_CLIENT_SECRET
    val redirectUri: String get() = BuildConfig.CHASTER_REDIRECT_URI

    val isConfigured: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    /** Build the authorize URL. [state] should be stored and checked on return. */
    fun buildAuthUrl(state: String): Uri =
        Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", redirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", state)
            .build()

    fun randomState(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    data class Tokens(val accessToken: String, val refreshToken: String?, val expiresInSec: Int)

    /** Exchange an authorization code for tokens. Blocking — call off the main thread. */
    @Throws(IOException::class)
    fun exchangeCode(code: String): Tokens {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("client_secret", clientSecret)
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .build()
        return postToken(form)
    }

    /** Refresh an access token. Blocking — call off the main thread. */
    @Throws(IOException::class)
    fun refresh(refreshToken: String): Tokens {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", clientId)
            .add("client_secret", clientSecret)
            .add("refresh_token", refreshToken)
            .build()
        return postToken(form)
    }

    private fun postToken(form: FormBody): Tokens {
        val req = Request.Builder().url(TOKEN_URL).post(form).build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                Log.w(TAG, "token endpoint ${resp.code}: $body")
                throw IOException("Token request failed: ${resp.code}")
            }
            val json = JSONObject(body)
            return Tokens(
                accessToken = json.getString("access_token"),
                refreshToken = json.optString("refresh_token").ifBlank { null },
                expiresInSec = json.optInt("expires_in", 300),
            )
        }
    }

    /** Persist tokens with an absolute expiry, leaving a small safety margin. */
    fun store(settings: Settings, tokens: Tokens) {
        settings.accessToken = tokens.accessToken
        if (tokens.refreshToken != null) settings.refreshToken = tokens.refreshToken
        settings.accessExpiresAt = System.currentTimeMillis() + (tokens.expiresInSec - 30).coerceAtLeast(0) * 1000L
    }

    /**
     * Return a valid access token, refreshing if needed. Blocking — call off the
     * main thread (e.g. from the sync loop or an OkHttp interceptor). Returns null
     * if there is no session or the refresh failed (user must log in again).
     */
    fun validAccessToken(settings: Settings): String? {
        val now = System.currentTimeMillis()
        if (settings.accessToken.isNotBlank() && now < settings.accessExpiresAt) {
            return settings.accessToken
        }
        val refresh = settings.refreshToken
        if (refresh.isBlank()) return settings.accessToken.ifBlank { null }
        return try {
            val tokens = refresh(refresh)
            store(settings, tokens)
            tokens.accessToken
        } catch (e: Exception) {
            Log.w(TAG, "refresh failed: ${e.message}")
            null
        }
    }
}
