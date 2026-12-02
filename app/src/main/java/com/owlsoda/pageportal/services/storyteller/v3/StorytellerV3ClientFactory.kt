package com.owlsoda.pageportal.services.storyteller.v3

import com.owlsoda.pageportal.services.ServiceManager
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Factory and cache for typed [StorytellerV3Api] clients backed by kotlinx.serialization.
 */
@Singleton
class StorytellerV3ClientFactory @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    private val apiCache = ConcurrentHashMap<String, StorytellerV3Api>()

    fun forBaseUrl(serverUrl: String, customClient: OkHttpClient? = null): StorytellerV3Api {
        val normalized = ServiceManager.normalizeUrl(serverUrl).trimEnd('/') + "/"
        if (customClient != null) {
            return buildApi(normalized, customClient)
        }
        return apiCache.getOrPut(normalized) {
            buildApi(normalized, okHttpClient)
        }
    }

    private fun buildApi(baseUrlWithSlash: String, client: OkHttpClient): StorytellerV3Api {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(baseUrlWithSlash)
            .client(client)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
            .create(StorytellerV3Api::class.java)
    }
}
