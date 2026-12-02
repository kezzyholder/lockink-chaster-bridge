package net.lockink.bridge.oauth

import android.net.Uri
import android.util.Base64
import android.util.Log
import net.lockink.bridge.BuildConfig
import net.lockink.bridge.config.Settings
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Chaster OAuth 2 (Keycloak) authorization-code flow with PKCE for a mobile app.
 *
 * Authorize: https://sso.chaster.app/auth/realms/app/protocol/openid-connect/auth
 * Token:     https://sso.chaster.app/auth/realms/app/protocol/openid-connect/token
 *
 * This is a PUBLIC client: no client secret is shipped in the app. PKCE (S256)
 * protects the authorization code instead — the recommended flow for native apps,
 * where a secret couldn't be kept private anyway. `offline_access` is requested so
 * the refresh token is long-lived and the app stays signed in.
 */
object ChasterOAuth {

    private const val TAG = "ChasterOAuth"
    private const val AUTH_URL = "https://sso.chaster.app/auth/realms/app/protocol/openid-connect/auth"
    private const val TOKEN_URL = "https://sso.chaster.app/auth/realms/app/protocol/openid-connect/token"
    private const val SCOPES = "openid profile locks:read offline_access"

    private val http = OkHttpClient()

    val clientId: String get() = BuildConfig.CHASTER_CLIENT_ID
    val redirectUri: String get() = BuildConfig.CHASTER_REDIRECT_URI

    val isConfigured: Boolean get() = clientId.isNotBlank()

    /**
     * Build the authorize URL. [state] and [codeChallenge] come from the values
     * stored at login (the matching code verifier is sent at token exchange).
     */
    fun buildAuthUrl(state: String, codeChallenge: String): Uri =
        Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", redirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()

    private fun randomUrlSafe(byteLen: Int): String {
        val bytes = ByteArray(byteLen)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun randomState(): String = randomUrlSafe(16)

    /** A fresh PKCE code verifier (URL-safe, within the 43–128 char range). */
    fun randomCodeVerifier(): String = randomUrlSafe(48)

    /** The S256 code challenge for a verifier: base64url(SHA-256(verifier)). */
    fun codeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    data class Tokens(val accessToken: String, val refreshToken: String?, val expiresInSec: Int)

    /** Exchange an authorization code for tokens (PKCE). Blocking — call off the main thread. */
    @Throws(IOException::class)
    fun exchangeCode(code: String, codeVerifier: String): Tokens {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", codeVerifier)
            .build()
        return postToken(form)
    }

    /** Refresh an access token. Blocking — call off the main thread. */
    @Throws(IOException::class)
    fun refresh(refreshToken: String): Tokens {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", clientId)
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
