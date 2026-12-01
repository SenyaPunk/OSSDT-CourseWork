// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path

data class NewMessage(val text: String, val kind: String = "text", val code: String? = null)

data class StatusResponse(val status: String)

data class ChannelPinBody(val pinned: Boolean)

interface MyApi {
    @GET("status") suspend fun getStatus(): StatusResponse

    @GET("channels") suspend fun channels(): List<ChannelDto>

    @PATCH("channels/{id}")
    suspend fun setChannelPinned(@Path("id") id: String, @Body body: ChannelPinBody): ChannelDto

    @DELETE("channels/{id}") suspend fun deleteChannel(@Path("id") id: String): StatusResponse

    @DELETE("messages/{id}") suspend fun deleteMessage(@Path("id") id: String): StatusResponse

    @GET("channels/{id}/messages") suspend fun messages(@Path("id") id: String): List<MessageDto>

    @POST("channels/{id}/messages")
    suspend fun send(
        @Path("id") id: String,
        @Header("Idempotency-Key") requestId: String,
        @Body body: NewMessage,
    ): MessageDto

    @GET("messages/{id}/replies") suspend fun replies(@Path("id") id: String): List<MessageDto>

    @POST("messages/{id}/replies")
    suspend fun reply(
        @Path("id") id: String,
        @Header("Idempotency-Key") requestId: String,
        @Body body: NewMessage,
    ): MessageDto
}
