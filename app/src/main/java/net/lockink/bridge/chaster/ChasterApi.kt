package net.lockink.bridge.chaster

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import net.lockink.bridge.config.Settings
import net.lockink.bridge.oauth.ChasterOAuth
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

/**
 * Chaster Public API. Base URL https://api.chaster.app.
 *
 * Auth is attached automatically by an interceptor that pulls a valid OAuth
 * access token from [Settings] (refreshing it when needed), or falls back to a
 * manually entered developer token. Call sites don't pass a token.
 */
interface ChasterApi {

    /** Current user's locks (as the wearer). status: active | archived | all. */
    @GET("locks")
    suspend fun getLocks(@Query("status") status: String = "active"): List<Lock>

    @GET("locks/{lockId}")
    suspend fun getLock(@Path("lockId") lockId: String): Lock

    /** The signed-in account (for showing the username). */
    @GET("auth/profile")
    suspend fun getProfile(): ChasterProfile

    @POST("locks/{lockId}/history")
    suspend fun getHistory(
        @Path("lockId") lockId: String,
        @Body body: HistoryRequest = HistoryRequest(),
    ): HistoryResponse

    companion object {
        const val BASE_URL = "https://api.chaster.app/"

        fun create(settings: Settings, enableLogging: Boolean = true): ChasterApi {
            val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .addInterceptor(AuthInterceptor(settings))
                .apply {
                    if (enableLogging) {
                        addInterceptor(HttpLoggingInterceptor().apply {
                            level = HttpLoggingInterceptor.Level.BASIC
                        })
                    }
                }
                .build()

            return Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(ChasterApi::class.java)
        }
    }

    /** Adds the bearer token (OAuth access token, else manual dev token). */
    private class AuthInterceptor(private val settings: Settings) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val token = ChasterOAuth.validAccessToken(settings)
                ?: settings.chasterToken.ifBlank { null }
            val builder = chain.request().newBuilder()
            if (token != null) builder.header("Authorization", "Bearer $token")
            return chain.proceed(builder.build())
        }
    }
}
