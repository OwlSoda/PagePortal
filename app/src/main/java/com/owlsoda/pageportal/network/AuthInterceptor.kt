package com.owlsoda.pageportal.network

import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Interceptor that attaches Storyteller Bearer authentication headers to outgoing requests
 * matching a configured server without blocking OkHttp dispatcher threads.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val credentialsCache: ServerCredentialsCache
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val requestUrl = originalRequest.url

        // Preserve explicit Authorization headers and skip external APIs (e.g. GitHub update checks)
        if (originalRequest.header("Authorization") != null ||
            requestUrl.host.equals("api.github.com", ignoreCase = true)
        ) {
            return chain.proceed(originalRequest)
        }

        val token = credentialsCache.resolveTokenFor(requestUrl)
            ?: return chain.proceed(originalRequest)

        val authenticatedRequest = originalRequest.newBuilder()
            .header("Authorization", "Bearer $token")
            .build()

        return chain.proceed(authenticatedRequest)
    }
}
