package com.colink.android.data.remote.api

import com.colink.android.data.remote.RawApiResponse
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.HeaderMap
import retrofit2.http.POST
import retrofit2.http.Url

interface TunnelApi {
    @RawApiResponse
    @GET
    suspend fun availability(
        @Url url: String,
        @Header("Authorization") authorization: String,
        @HeaderMap signedHeaders: Map<String, String>,
    ): Response<ResponseBody>

    @RawApiResponse
    @POST
    suspend fun allocate(
        @Url url: String,
        @Header("Authorization") authorization: String,
        @HeaderMap signedHeaders: Map<String, String>,
        @Body request: RequestBody,
    ): Response<ResponseBody>

    @RawApiResponse
    @POST
    suspend fun ticket(
        @Url url: String,
        @Header("Authorization") authorization: String,
        @HeaderMap signedHeaders: Map<String, String>,
    ): Response<ResponseBody>

    @RawApiResponse
    @DELETE
    suspend fun cancel(
        @Url url: String,
        @Header("Authorization") authorization: String,
        @HeaderMap signedHeaders: Map<String, String>,
    ): Response<ResponseBody>
}
