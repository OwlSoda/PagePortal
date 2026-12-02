package com.owlsoda.pageportal.services.storyteller.v3

import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.Response
import retrofit2.http.*

/**
 * Complete typed Retrofit contract for Storyteller v2.6+ and v3.0+ servers.
 * Powered by kotlinx.serialization for null-safe, reflection-free deserialization.
 */
interface StorytellerV3Api {

    // ─── Auth & Identity ─────────────────────────────────────────────────────

    @POST("api/v2/device/start")
    suspend fun startDeviceAuth(): DeviceAuthStartResponse

    @POST("api/v2/device/token")
    suspend fun pollDeviceToken(
        @Body request: DeviceAuthTokenRequest
    ): Response<DeviceAuthTokenResponse>

    @Multipart
    @POST("api/v2/token")
    suspend fun loginPassword(
        @Part("usernameOrEmail") username: RequestBody,
        @Part("password") password: RequestBody
    ): DeviceAuthTokenResponse

    @GET("api/v2/user")
    suspend fun getCurrentUser(): V3UserProfile

    @GET("api/v2/validate")
    suspend fun validateToken(): Response<Unit>

    // ─── Books & Discovery ───────────────────────────────────────────────────

    @GET("api/v2/books")
    suspend fun listBooks(
        @Query("search") search: String? = null,
        @Query("collection") collectionUuid: String? = null,
        @Query("series") seriesUuid: String? = null,
        @Query("status") statusUuid: String? = null,
        @Query("mediaFilter") mediaFilter: String? = null,
        @Query("orderBy") orderBy: String? = null,
        @Query("orderDirection") orderDirection: String? = null,
        @Query("limit") limit: Int? = null,
        @Query("offset") offset: Int? = null
    ): List<V3BookDto>

    @GET("api/v2/books/{bookId}")
    suspend fun getBook(@Path("bookId") bookId: String): V3BookDto

    @GET("api/v2/books/next-up")
    suspend fun getNextUp(): List<V3BookDto>

    @Multipart
    @PUT("api/v2/books/{bookId}")
    suspend fun updateBookMultipart(
        @Path("bookId") bookId: String,
        @Part parts: List<MultipartBody.Part>
    ): V3BookDto

    // ─── V3 Progression & V2 Position Sync ───────────────────────────────────

    @GET("api/v3/books/{bookId}/progress")
    suspend fun getV3Progress(
        @Path("bookId") bookId: String,
        @Query("format") format: String
    ): Response<ProgressionDocument>

    @POST("api/v3/books/{bookId}/progress")
    suspend fun postV3Progress(
        @Path("bookId") bookId: String,
        @Query("format") format: String,
        @Body document: ProgressionDocument
    ): Response<okhttp3.ResponseBody>

    @GET("api/v2/books/{bookId}/positions")
    suspend fun getV2Position(
        @Path("bookId") bookId: String
    ): Response<V2PositionPayload>

    @POST("api/v2/books/{bookId}/positions")
    suspend fun postV2Position(
        @Path("bookId") bookId: String,
        @Body position: V2PositionPayload
    ): Response<Unit>

    // ─── Shelves, Statuses, Home & Ratings ───────────────────────────────────

    @GET("api/v2/shelves")
    suspend fun listShelves(): List<V3ShelfDto>

    @POST("api/v2/shelves")
    suspend fun createShelf(@Body request: CreateShelfRequest): V3ShelfDto

    @DELETE("api/v2/shelves/{uuid}")
    suspend fun deleteShelf(@Path("uuid") uuid: String): Response<Unit>

    @GET("api/v2/shelves/{uuid}/books")
    suspend fun getShelfBooks(@Path("uuid") uuid: String): List<V3BookDto>

    @POST("api/v2/shelves/{uuid}/books")
    suspend fun addBooksToShelf(
        @Path("uuid") uuid: String,
        @Body request: ShelfBooksMutationRequest
    ): Response<Unit>

    @HTTP(method = "DELETE", path = "api/v2/shelves/{uuid}/books", hasBody = true)
    suspend fun removeBooksFromShelf(
        @Path("uuid") uuid: String,
        @Body request: ShelfBooksMutationRequest
    ): Response<Unit>

    @GET("api/v2/statuses")
    suspend fun listStatuses(): List<V3StatusDto>

    @PUT("api/v2/books/status")
    suspend fun updateBooksStatus(@Body request: BulkStatusRequest): Response<Unit>

    @POST("api/v2/books/tags")
    suspend fun addTagsToBooks(@Body request: BulkTagsRequest): Response<Unit>

    @GET("api/v2/home/sections")
    suspend fun getHomeSections(): List<HomeSectionDto>

    @GET("api/v2/home/stats")
    suspend fun getHomeStats(): HomeStatsDto

    @GET("api/v2/books/{bookId}/rating")
    suspend fun getBookRating(@Path("bookId") bookId: String): Response<V3RatingDto>

    @PUT("api/v2/books/{bookId}/rating")
    suspend fun updateBookRating(
        @Path("bookId") bookId: String,
        @Body rating: V3RatingDto
    ): V3RatingDto

    @DELETE("api/v2/books/{bookId}/rating")
    suspend fun deleteBookRating(@Path("bookId") bookId: String): Response<Unit>

    // ─── Collections, Creators, Series, Tags ─────────────────────────────────

    @GET("api/v2/collections")
    suspend fun listCollections(): List<V3CollectionDto>

    @GET("api/v2/creators")
    suspend fun listCreators(): List<V3CreatorDto>

    @GET("api/v2/series")
    suspend fun listSeries(): List<V3SeriesRefDto>

    @GET("api/v2/tags")
    suspend fun listTags(): List<V3TagDto>

    // ─── Jobs & Alignment ────────────────────────────────────────────────────

    @GET("api/v2/jobs")
    suspend fun listJobs(): List<V3JobDto>

    @GET("api/v2/jobs/estimate")
    suspend fun getJobEstimate(): Response<V3JobEstimateDto>

    @POST("api/v2/books/{bookId}/process")
    suspend fun startAlignment(
        @Path("bookId") bookId: String,
        @Query("restart") restart: Boolean? = null
    ): Response<Unit>

    @DELETE("api/v2/books/{bookId}/process")
    suspend fun cancelAlignment(@Path("bookId") bookId: String): Response<Unit>

    @GET("api/v2/books/{bookId}/alignment-report")
    suspend fun getAlignmentReport(
        @Path("bookId") bookId: String
    ): Response<V3AlignmentReportDto>

    @GET("api/v2/books/{bookId}/alignment-decisions")
    suspend fun getAlignmentDecisions(
        @Path("bookId") bookId: String
    ): Response<List<V3AlignmentDecisionDto>>

    @PUT("api/v2/books/{bookId}/alignment-decisions")
    suspend fun putAlignmentDecision(
        @Path("bookId") bookId: String,
        @Body request: UpdateAlignmentDecisionRequest
    ): Response<V3AlignmentDecisionDto>
}
