package at.example.einkauf.data.api

import at.example.einkauf.api.apis.AuthApi
import at.example.einkauf.api.apis.HouseholdsApi
import at.example.einkauf.api.apis.ItemsApi
import at.example.einkauf.api.apis.ListsApi
import at.example.einkauf.api.apis.MeApi
import at.example.einkauf.api.apis.ProductsApi
import at.example.einkauf.api.apis.PushApi
import at.example.einkauf.api.apis.ScansApi
import at.example.einkauf.api.infrastructure.Serializer
import at.example.einkauf.api.models.ConflictError
import at.example.einkauf.api.models.Error
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import java.util.concurrent.TimeUnit

/** Supplies the bearer token; `onUnauthorized` is called on any 401 with the token that request carried. */
interface TokenProvider {
    fun token(): String?
    fun onUnauthorized(requestToken: String?)
}

/**
 * Builds the generated Retrofit interfaces (SPEC §3: clients are generated,
 * never hand-written). Only the transport setup lives here.
 */
class ApiFactory(baseUrl: String, private val tokens: TokenProvider, userAgent: String) {
    val json: Json = Json {
        serializersModule = Serializer.kotlinxSerializationAdapters
        ignoreUnknownKeys = true
        // Optional fields are omitted instead of sent as null (the API rejects null for optional fields).
        explicitNulls = false
        encodeDefaults = true
    }

    private val auth = Interceptor { chain ->
        val builder = chain.request().newBuilder().header("User-Agent", userAgent)
        val token = tokens.token()
        token?.let { builder.header("Authorization", "Bearer $it") }
        val response = chain.proceed(builder.build())
        if (response.code == 401 && chain.request().url.encodedPath.startsWith("/v1/auth/").not()) tokens.onUnauthorized(token)
        response
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(auth)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Client for the SSE stream: the server pings every 20 s, so 60 s without data means a dead connection. */
    val streamClient: OkHttpClient = client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    val baseUrl: String = baseUrl.trimEnd('/') + "/"

    private val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl(this.baseUrl)
        .client(client)
        .addConverterFactory(ScalarsConverterFactory.create())
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    val authApi: AuthApi = retrofit.create(AuthApi::class.java)
    val me: MeApi = retrofit.create(MeApi::class.java)
    val households: HouseholdsApi = retrofit.create(HouseholdsApi::class.java)
    val lists: ListsApi = retrofit.create(ListsApi::class.java)
    val items: ItemsApi = retrofit.create(ItemsApi::class.java)
    val scans: ScansApi = retrofit.create(ScansApi::class.java)
    val products: ProductsApi = retrofit.create(ProductsApi::class.java)
    val push: PushApi = retrofit.create(PushApi::class.java)

    fun errorCode(response: Response<*>): String? = runCatching {
        json.decodeFromString(Error.serializer(), response.errorBody()!!.string()).error.code
    }.getOrNull()

    fun conflict(response: Response<*>): ConflictError? = runCatching {
        json.decodeFromString(ConflictError.serializer(), response.errorBody()!!.string())
    }.getOrNull()
}

/** HTTP error with the API error code. */
class ApiException(val status: Int, val code: String?) : Exception("HTTP $status ${code ?: ""}".trim())

fun <T> Response<T>.bodyOrThrow(factory: ApiFactory): T {
    if (isSuccessful) {
        @Suppress("UNCHECKED_CAST")
        return body() ?: (Unit as T)
    }
    throw ApiException(code(), factory.errorCode(this))
}
