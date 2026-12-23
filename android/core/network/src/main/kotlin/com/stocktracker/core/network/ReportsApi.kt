package com.stocktracker.core.network

import kotlinx.serialization.Serializable
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT

/** An empty [address] removes the company's news page. No defaults: PersistJson would drop them. */
@Serializable
data class NewsSourceBody(val ticker: String, val address: String)

/**
 * The `/api/reports` routes of server/reports.js. The bodies stay raw so that a web page from a
 * server without these routes can be told from a broken answer.
 */
interface ReportsApi {
    @GET("api/reports")
    suspend fun get(): Response<ResponseBody>

    @POST("api/reports/refresh")
    suspend fun refresh(): Response<ResponseBody>

    @PUT("api/reports/news-source")
    suspend fun setNewsSource(@Body body: NewsSourceBody): Response<ResponseBody>
}
