// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import com.google.gson.Gson
import com.google.gson.JsonParseException
import java.io.IOException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import ru.senyapunk.devsyncmessenger.domain.model.ChannelUpdate

class ChannelEvents
internal constructor(private val base: HttpUrl, private val client: OkHttpClient) {
    private val gson = Gson()

    fun stream(channelId: String): Flow<ChannelUpdate> = callbackFlow {
        val url =
            base
                .newBuilder()
                .addPathSegment("channels")
                .addPathSegment(channelId)
                .addPathSegment("events")
                .build()
        val request = Request.Builder().url(url).header("Accept", "text/event-stream").build()
        val call = client.newCall(request)
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    close(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            val body = it.body ?: throw IOException("Missing channel event stream")
                            val type = body.contentType()
                            if (
                                it.code != 200 ||
                                    type?.type != "text" ||
                                    type.subtype != "event-stream"
                            )
                                throw IOException("Channel event stream unavailable")
                            val source = body.source()
                            var first = true
                            while (!call.isCanceled()) {
                                val update = source.readUpdate(channelId, gson)
                                if (first != (update == ChannelUpdate.Ready))
                                    throw IOException("Expected exactly one initial ready event")
                                first = false
                                // Never drop an event silently. A reconnect obtains a fresh
                                // snapshot.
                                if (trySend(update).isFailure)
                                    throw IOException("Event consumer busy")
                            }
                        }
                    } catch (error: IOException) {
                        close(error)
                    }
                }
            }
        )
        awaitClose { call.cancel() }
    }
}

// Bound each event, including escaped 40,000-character snippets. Heartbeat comments carry no data.
internal fun BufferedSource.readUpdate(channelId: String, gson: Gson): ChannelUpdate {
    var event = ""
    val data = StringBuilder()
    while (true) {
        val line = readUtf8LineStrict(256 * 1024L - data.length)
        when {
            line.isEmpty() -> {
                if (data.isNotEmpty()) {
                    when (event) {
                        "ready" -> return ChannelUpdate.Ready
                        "refresh" -> return ChannelUpdate.Refresh
                        "message" -> {
                            val dto =
                                try {
                                    gson.fromJson(data.toString(), MessageDto::class.java)
                                } catch (error: JsonParseException) {
                                    throw IOException("Invalid channel event", error)
                                }
                            val message = dto?.toDomain() ?: throw IOException("Empty message")
                            if (
                                message.channelId != channelId ||
                                    (message.parentId != null && (dto.parentReplies ?: 0) <= 0)
                            )
                                throw IOException("Inconsistent channel event")
                            return ChannelUpdate.Posted(message, dto.parentReplies)
                        }
                    }
                }
                event = ""
                data.clear()
            }
            line.startsWith("event:") -> event = line.substringAfter(':').trim()
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substringAfter(':').removePrefix(" "))
            }
        }
    }
}
