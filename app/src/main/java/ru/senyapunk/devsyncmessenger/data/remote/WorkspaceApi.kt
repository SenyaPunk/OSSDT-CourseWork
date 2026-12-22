// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import retrofit2.http.*

data class IntegrationDto(
    val id: String?,
    val name: String?,
    val channelId: String?,
    val state: String?,
    val provider: String? = null,
    val secret: String? = null,
    val webhookPath: String? = null,
    val signingToken: String? = null,
    val lastReceivedAt: String? = null,
    val lastTestAt: String? = null,
)

data class IntegrationRequest(
    val name: String,
    val channelId: String,
    val provider: String = "github",
)

interface WorkspaceApi {
    @POST("channels") suspend fun createChannel(@Body body: NameBody): ChannelDto

    @GET("channels/{id}/members")
    suspend fun channelMembers(@Path("id") id: String): List<MemberDto>

    @POST("integrations/{id}/rotate") suspend fun rotate(@Path("id") id: String): IntegrationDto

    @POST("integrations/{id}/test")
    suspend fun testIntegration(@Path("id") id: String): IntegrationDto

    @POST("export") suspend fun export(@Body body: ExportBody): okhttp3.ResponseBody

    @GET("search")
    suspend fun search(@Query("q") query: String, @Query("filter") filter: String): List<MessageDto>

    @GET("activity") suspend fun activity(): List<MessageDto>

    @GET("integrations") suspend fun integrations(): List<IntegrationDto>

    @POST("integrations") suspend fun addIntegration(@Body body: IntegrationRequest): IntegrationDto

    @DELETE("integrations/{id}")
    suspend fun removeIntegration(@Path("id") id: String): StatusResponse

    @POST("direct/{person}") suspend fun openDirect(@Path("person") person: String): ChannelDto
}

data class ExportBody(
    val start: String,
    val end: String,
    val password: String,
    val includeUndated: Boolean,
)
