// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import com.google.gson.Gson
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.RequestCredentials
import ru.senyapunk.devsyncmessenger.data.SessionSource
import ru.senyapunk.devsyncmessenger.data.remote.ApiFactory
import ru.senyapunk.devsyncmessenger.data.remote.readUpdate
import ru.senyapunk.devsyncmessenger.domain.model.ChannelUpdate

class ChannelEventsTest {
    private val payload =
        """{"id":"new","channelId":"team","author":"Dev","authorId":"u","time":"12:30","text":"Привет\nworld","kind":"text","replies":0}"""

    @Test
    fun authenticatedStreamDeliversUtf8AndCancellationClosesTheSocket() = runBlocking {
        val session =
            object : SessionSource {
                override fun credentials() = RequestCredentials("test-token", "workspace")

                override fun invalidate(token: String) = fail("Unexpected authentication failure")
            }
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val peer =
                async(Dispatchers.IO) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        val headers =
                            generateSequence { reader.readLine() }
                                .takeWhile { it.isNotEmpty() }
                                .toList()
                        assertEquals("GET /api/channels/team/events HTTP/1.1", headers.first())
                        assertTrue("Authorization: Bearer test-token" in headers)
                        assertTrue("X-Workspace-Id: workspace" in headers)
                        assertTrue("Accept: text/event-stream" in headers)
                        val response =
                            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\n\r\n" +
                                "event: ready\r\ndata: {}\r\n\r\n: keep-alive\n\n" +
                                "event: message\ndata: $payload\n\nevent: refresh\ndata: {}\n\n"
                        socket.getOutputStream().write(response.toByteArray())
                        assertEquals(-1, reader.read())
                    }
                }
            val source =
                ApiFactory.events("http://127.0.0.1:" + server.localPort + "/api/", session)
            val events = withTimeout(5000) { source.stream("team").take(3).toList() }
            assertEquals(ChannelUpdate.Ready, events.first())
            val message = (events[1] as ChannelUpdate.Posted).message
            assertEquals("Привет\nworld", message.text)
            assertEquals("u", message.authorId)
            assertEquals(ChannelUpdate.Refresh, events.last())
            peer.await()
        }
    }

    @Test
    fun rejectsInvalidAndMisroutedEventsAndRequiresAnExactThreadCount() {
        val gson = Gson()
        fun parse(json: String) =
            Buffer().writeUtf8("event: message\ndata: $json\n\n").readUpdate("team", gson)
        val reply = payload.dropLast(1) + ""","parentId":"m1"}"""
        for (invalid in
            listOf(
                "null",
                "{",
                "{}",
                payload.replace("team", "another"),
                reply,
                "X".repeat(262145),
            )) {
            assertThrows(IOException::class.java) { parse(invalid) }
        }
        val posted = parse(reply.dropLast(1) + ""","parentReplies":4}""") as ChannelUpdate.Posted
        assertEquals(4, posted.parentReplies)
        assertEquals("m1", posted.message.parentId)
    }
}
