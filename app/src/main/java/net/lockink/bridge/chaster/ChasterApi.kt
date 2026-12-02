package net.lockink.bridge.chaster

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

/**
 * Chaster Public API. Base URL https://api.chaster.app.
 *
 * Auth: a personal **developer token** (bearer). Created in Chaster developer
 * interface -> your application -> Tokens. This replaces OAuth entirely for
 * reading your own lock. Header: "Authorization: Bearer <token>".
 */
interface ChasterApi {

    /** Current user's locks (as the wearer). status: active | archived | all. */
    @GET("locks")
    suspend fun getLocks(
        @Header("Authorization") auth: String,
        @Query("status") status: String = "active",
    ): List<Lock>

    @GET("locks/{lockId}")
    suspend fun getLock(
        @Header("Authorization") auth: String,
        @Path("lockId") lockId: String,
    ): Lock

    @POST("locks/{lockId}/history")
    suspend fun getHistory(
        @Header("Authorization") auth: String,
        @Path("lockId") lockId: String,
        @Body body: HistoryRequest = HistoryRequest(),
    ): HistoryResponse

    companion object {
        const val BASE_URL = "https://api.chaster.app/"

        fun bearer(token: String) = "Bearer ${token.trim()}"

        fun create(enableLogging: Boolean = true): ChasterApi {
            val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .apply {
                    if (enableLogging) {
                        addInterceptor(HttpLoggingInterceptor().apply {
                            // BASIC only — never log the Authorization header body.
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
}
