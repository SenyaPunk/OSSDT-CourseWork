// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import okhttp3.ResponseBody
import retrofit2.http.*

data class UploadBody(val name: String, val data: String, val text: String)

interface AttachmentApi {
    @POST("channels/{id}/files")
    suspend fun upload(
        @Path("id") id: String,
        @Header("Idempotency-Key") requestId: String,
        @Body body: UploadBody,
    ): MessageDto

    @POST("messages/{id}/files")
    suspend fun reply(
        @Path("id") id: String,
        @Header("Idempotency-Key") requestId: String,
        @Body body: UploadBody,
    ): MessageDto

    @Streaming @GET("files/{id}") suspend fun download(@Path("id") id: String): ResponseBody
}
